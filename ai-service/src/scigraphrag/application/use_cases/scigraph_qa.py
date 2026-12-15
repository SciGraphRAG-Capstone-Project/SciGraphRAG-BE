"""Product adapter for SciGraph Q2-Q8b over an authorized Project/build scope."""

from __future__ import annotations

import json
from collections.abc import Callable
from typing import TYPE_CHECKING, cast

from scigraphrag.application.dto.graph_api import QaRequest
from scigraphrag.application.ports.outbound.graph_repository import GraphRepository
from scigraphrag.application.ports.outbound.model_provider import (
    ChatMessage,
    EmbeddingProvider,
    LlmProvider,
    StructuredGenerationRequest,
)
from scigraphrag.pipeline.retrieval.planning import CompiledPlan, CompiledStep, Direction
from scigraphrag.pipeline.retrieval.scigraph_compute import compute_scigraph_answer
from scigraphrag.pipeline.retrieval.scigraph_plan import (
    SciGraphPlan,
    SciGraphPlanError,
    compile_scigraph_plan,
    scigraph_plan_schema,
)
from scigraphrag.pipeline.source.artifact import JsonObject

if TYPE_CHECKING:
    from scigraphrag.application.ports.outbound.graph_repository import (
        GraphPathCandidate,
        PlanRetrievalResult,
    )


def _insufficient(request: QaRequest, code: str, detail: str) -> JsonObject:
    return {
        "resultId": str(request.resultId),
        "buildId": str(request.buildId),
        "outcome": "INSUFFICIENT_EVIDENCE",
        "answer": detail,
        "citations": [],
        "evidencePaths": [],
        "retrievalSummary": {"planType": "SCIGRAPH_V2", "failureCode": code},
    }


def _propose(
    llm: LlmProvider,
    question: str,
    max_output_tokens: int,
    *,
    previous: JsonObject | None = None,
    error: str | None = None,
) -> JsonObject:
    if previous is None:
        system = (
            "SciGraph Q2: decompose the question into one of LINEAR, VERIFY, "
            "PARALLEL_COMPARE, CONVERGING. Each step names a source entity or a previous "
            "variable, relation text, target variable, branch, answer kind, and a semantic "
            "search text. Do not invent entities, types, predicates or facts. Two-branch "
            "plans need exactly branches a and b. VERIFY requires an expected named entity."
        )
        user = f"Question: {question}"
    else:
        system = "SciGraph Q3: repair the invalid Q2 plan once without changing the question."
        user = (
            f"Question: {question}\nValidation error: {error}\n"
            f"Previous plan: {json.dumps(previous, ensure_ascii=False)}"
        )
    return llm.generate_structured(
        StructuredGenerationRequest(
            messages=(
                ChatMessage(role="system", content=system),
                ChatMessage(role="user", content=user),
            ),
            json_schema=scigraph_plan_schema(),
            max_output_tokens=max_output_tokens,
        )
    ).value


def run_scigraph_qa(
    request: QaRequest,
    *,
    repository: GraphRepository,
    embeddings: EmbeddingProvider,
    llm: LlmProvider,
    max_hops: int,
    candidate_budget: int,
    max_output_tokens: int,
    answer_from_contexts: Callable[[QaRequest, tuple[JsonObject, ...], JsonObject], JsonObject],
) -> JsonObject:
    """Q2/Q3 plan, Q4/Q5 link/search, Q6 traverse, Q7 compute, Q8 answer, Q8b retry."""
    proposal = _propose(llm, request.question, max_output_tokens)
    repaired = False
    try:
        plan, fixes = compile_scigraph_plan(proposal, question=request.question, max_steps=max_hops)
    except SciGraphPlanError as first_error:
        repaired = True
        repaired_value = _propose(
            llm,
            request.question,
            max_output_tokens,
            previous=proposal,
            error=str(first_error),
        )
        try:
            plan, fixes = compile_scigraph_plan(
                repaired_value, question=request.question, max_steps=max_hops
            )
        except SciGraphPlanError as final_error:
            return _insufficient(request, "INVALID_QUERY_PLAN", str(final_error))

    branches: dict[str | None, tuple[GraphPathCandidate, ...]] = {}
    retrieved: dict[str | None, PlanRetrievalResult] = {}
    question_embedding = embeddings.embed((request.question,))
    if len(question_embedding.vectors) != 1:
        raise ValueError("SciGraph Q5 question vector is incomplete")
    for branch, chain in plan.chains().items():
        vector_texts = (
            chain[0].source_entity_mention,
            *(step.semantic_search_text for step in chain),
        )
        vector_batch = embeddings.embed(vector_texts)
        if len(vector_batch.vectors) != len(vector_texts):
            raise ValueError("SciGraph Q4/Q5 query vector batch is incomplete")
        if vector_batch.response_model != question_embedding.response_model:
            raise ValueError("SciGraph Q5 embedding model changed during one question")
        compiled_steps: list[CompiledStep] = []
        for index, step in enumerate(chain):
            predicates = repository.match_scigraph_predicates(
                request.projectId,
                request.buildId,
                step.relation_text,
                vector_batch.vectors[index + 1],
                vector_batch.response_model,
                5,
            )
            if not predicates:
                return _insufficient(
                    request, "NO_RELATION_CANDIDATE", "No graph relation matched the query plan."
                )
            compiled_steps.append(
                CompiledStep(
                    step.step_id,
                    step.source_entity_mention if index == 0 else chain[index - 1].target_variable,
                    step.target_variable,
                    step.semantic_search_text,
                    predicates,
                    Direction.ANY,
                    (),
                    None,
                    None,
                    (),
                    tuple((item.type, item.value) for item in step.constraints),
                )
            )
        branch_plan = CompiledPlan(
            chain[0].source_entity_mention,
            chain[0].source_entity_mention,
            chain[-1].target_variable,
            tuple(compiled_steps),
        )
        result = repository.retrieve_linear_plan(
            request.projectId,
            request.buildId,
            branch_plan,
            vector_batch.vectors[0],
            vector_batch.vectors[1:],
            embedding_model=vector_batch.response_model,
            evidence_limit=max(request.maxEvidenceItems, len(chain)),
            candidate_budget=candidate_budget,
            root_linking_method_id="research-v2-triple-first-v1",
            root_max_seeds=2,
            question_vector=question_embedding.vectors[0],
        )
        retrieved[branch] = result
        branches[branch] = result.paths

    computed = compute_scigraph_answer(plan, branches)
    if not computed.paths:
        return _insufficient(
            request,
            computed.status,
            "No evidence-backed paths satisfy the SciGraph plan.",
        )
    selected_ids = tuple(
        dict.fromkeys(claim_id for path in computed.paths for claim_id in path.claim_ids)
    )
    all_contexts = (context for result in retrieved.values() for context in result.contexts)
    by_id = {str(context.get("claimId")): context for context in all_contexts}
    contexts = tuple(by_id[claim_id] for claim_id in selected_ids if claim_id in by_id)
    if not contexts:
        return _insufficient(
            request, "NO_CITABLE_EVIDENCE", "Selected paths have no source evidence."
        )
    summary: JsonObject = {
        "pipeline": "scigraph-v2",
        "planType": plan.plan_type,
        "q3Repaired": repaired,
        "q3AutoFixes": list(fixes),
        "q4Method": "triple-first",
        "q8bAttempted": False,
        "stepCount": len(plan.steps),
        "candidatePathCount": sum(result.candidate_path_count for result in retrieved.values()),
        "computedStatus": computed.status,
        "computedAnswer": computed.answer,
        "computedTrace": cast(JsonObject, computed.trace),
    }
    answer = answer_from_contexts(request, contexts, summary)
    if answer.get("outcome") == "ANSWERED":
        return _bind_computed_answer(answer, plan, computed.answer)
    if str(answer.get("answer", "")).strip().casefold() not in {"unknown", "unknown."}:
        return answer
    recovery = repository.recover_scigraph_claims(
        request.projectId,
        request.buildId,
        question_embedding.vectors[0],
        question_embedding.response_model,
        min(request.maxEvidenceItems, 12),
    )
    summary["q8bAttempted"] = True
    if not recovery:
        return answer
    recovered = answer_from_contexts(request, recovery, {**summary, "q8bClaimCount": len(recovery)})
    return (
        _bind_computed_answer(recovered, plan, computed.answer)
        if recovered.get("outcome") == "ANSWERED"
        else answer
    )


def _bind_computed_answer(
    response: JsonObject, plan: SciGraphPlan, computed_answer: str | None
) -> JsonObject:
    if plan.plan_type != "LINEAR" and computed_answer is not None:
        # Q7's deterministic result must not be contradicted by Q8 prose.
        response["answer"] = computed_answer
    return response
