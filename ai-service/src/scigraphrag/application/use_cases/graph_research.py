"""Evidence-grounded graph research use cases."""

import json
import logging
from datetime import UTC, datetime
from uuid import UUID

from scigraphrag.application.dto.graph_api import (
    AssertionSearchRequest,
    CurationActionType,
    CurationRequest,
    EvidenceRequest,
    FindingValidityRequest,
    GraphQueryRequest,
    HiddenPathOverviewRequest,
    HiddenPathRequest,
    JsonObject,
    QaRequest,
)
from scigraphrag.application.ports.outbound.graph_repository import (
    AcceptanceEmbedding,
    GraphRepository,
)
from scigraphrag.application.ports.outbound.model_provider import (
    ChatMessage,
    EmbeddingProvider,
    LlmProvider,
    StructuredGenerationRequest,
)
from scigraphrag.pipeline.retrieval.planning import (
    QueryPlanError,
    compile_query_plan,
    query_plan_schema,
)

HIDDEN_PATH_SEMANTIC_QUERY = "scientific connections across active graph"

logger = logging.getLogger(__name__)


class TraversalBudgetError(ValueError):
    """A request exceeds the explicit versioned runtime safety bound."""


class GraphResearch:
    def __init__(
        self,
        repository: GraphRepository,
        embeddings: EmbeddingProvider,
        llm: LlmProvider,
        *,
        max_hops: int,
        max_paths: int,
        traversal_method_id: str,
        traversal_candidate_budget: int,
        llm_max_output_tokens: int,
        qa_root_linking_method_id: str = "research-v1-verified-name-v1",
        qa_root_max_seeds: int = 1,
    ) -> None:
        if (
            max_hops < 1
            or max_paths < 1
            or traversal_candidate_budget < 1
            or qa_root_max_seeds < 1
            or not traversal_method_id.strip()
            or qa_root_linking_method_id
            not in {
                "research-v1-verified-name-v1",
                "research-v2-triple-first-v1",
            }
        ):
            raise ValueError("explicit traversal safety configuration is required")
        self._repository = repository
        self._embeddings = embeddings
        self._llm = llm
        self._max_hops = max_hops
        self._max_paths = max_paths
        self._traversal_method_id = traversal_method_id
        self._traversal_candidate_budget = traversal_candidate_budget
        self._llm_max_output_tokens = llm_max_output_tokens
        self._qa_root_linking_method_id = qa_root_linking_method_id
        self._qa_root_max_seeds = qa_root_max_seeds

    def query(self, request: GraphQueryRequest) -> JsonObject:
        return self._repository.query(request)

    def evidence(self, request: EvidenceRequest) -> JsonObject:
        return self._repository.evidence(request)

    def qa(self, request: QaRequest) -> JsonObject:
        predicates = self._repository.predicate_registry(request.projectId, request.buildId)
        plan_proposal = self._llm.generate_structured(
            StructuredGenerationRequest(
                messages=(
                    ChatMessage(
                        role="system",
                        content=(
                            "Propose one continuous LINEAR scientific graph query plan. Each "
                            "step is exactly one CLAIM_LINK hop. Use only the supplied predicate "
                            "registry. Do not repair ambiguity, invent predicates, or emit "
                            "PARALLEL_COMPARE/CONVERGING. The first step dependsOn is null; every "
                            "later step depends on the immediately preceding step. Claim storage "
                            "orientation and optional constraint vocabularies are not supplied, so "
                            "every step must use direction ANY, empty targetEntityTypes and "
                            "contextTerms, and null polarity and modality."
                        ),
                    ),
                    ChatMessage(
                        role="user",
                        content=(
                            f"Question: {request.question}\n"
                            f"Predicate registry: {json.dumps(sorted(predicates))}"
                        ),
                    ),
                ),
                json_schema=query_plan_schema(),
                max_output_tokens=self._llm_max_output_tokens,
            )
        ).value
        try:
            plan = compile_query_plan(
                plan_proposal,
                predicate_registry=predicates,
                max_steps=self._max_hops,
            )
        except QueryPlanError as error:
            return _insufficient(request, "INVALID_QUERY_PLAN", str(error))
        embedding = self._embeddings.embed(
            (plan.root_mention, *(step.semantic_search_text for step in plan.steps))
        )
        if len(embedding.vectors) != len(plan.steps) + 1:
            raise ValueError("embedding provider returned an incomplete query vector batch")
        retrieval = self._repository.retrieve_linear_plan(
            request.projectId,
            request.buildId,
            plan,
            embedding.vectors[0],
            embedding.vectors[1:],
            embedding_model=embedding.response_model,
            evidence_limit=request.maxEvidenceItems,
            candidate_budget=self._traversal_candidate_budget,
            root_linking_method_id=self._qa_root_linking_method_id,
            root_max_seeds=self._qa_root_max_seeds,
        )
        contexts = retrieval.contexts
        if not contexts:
            logger.info(
                "QA plan produced no eligible path correlation_id=%s build_id=%s root=%r "
                "steps=%s failure=%s",
                request.correlationId,
                request.buildId,
                plan.root_mention,
                [
                    {
                        "predicates": step.candidate_predicates,
                        "direction": step.direction,
                        "targetEntityTypes": step.target_entity_types,
                        "polarity": step.polarity,
                        "modality": step.modality,
                        "contextTerms": step.context_terms,
                    }
                    for step in plan.steps
                ],
                retrieval.failure_code,
            )
            return _insufficient(
                request,
                retrieval.failure_code or "NO_GROUNDED_PATH",
                "No eligible evidence-grounded path satisfied the compiled query plan.",
                root_entity_id=retrieval.root_entity_id,
                candidate_path_count=retrieval.candidate_path_count,
                root_candidate_count=retrieval.root_candidate_count,
                root_linking_method_id=retrieval.root_linking_method_id,
            )
        grounded = json.dumps(contexts, ensure_ascii=False, separators=(",", ":"))
        generated = self._llm.generate_structured(
            StructuredGenerationRequest(
                messages=(
                    ChatMessage(
                        role="system",
                        content=(
                            "Answer only from the supplied eligible scientific claims. Preserve "
                            "metrics, datasets, conditions, qualifiers, uncertainty and citation "
                            "identifiers. If support is insufficient, return that outcome."
                        ),
                    ),
                    ChatMessage(
                        role="user",
                        content=f"Question: {request.question}\nGrounded claims: {grounded}",
                    ),
                ),
                json_schema=_qa_schema(),
                max_output_tokens=self._llm_max_output_tokens,
            )
        ).value
        outcome = generated.get("outcome")
        if outcome not in {"ANSWERED", "INSUFFICIENT_EVIDENCE"}:
            raise ValueError("LLM response has an unsupported QA outcome")
        allowed = _citation_index(contexts)
        grounded_citations = list(allowed.values()) if outcome == "ANSWERED" else []
        if outcome == "ANSWERED" and not grounded_citations:
            return _insufficient(
                request,
                "NO_CITABLE_EVIDENCE",
                "Retrieved claims did not contain a citable evidence unit.",
                root_entity_id=retrieval.root_entity_id,
                candidate_path_count=retrieval.candidate_path_count,
                root_candidate_count=retrieval.root_candidate_count,
                root_linking_method_id=retrieval.root_linking_method_id,
            )
        result: JsonObject = {
            "resultId": str(request.resultId),
            "buildId": str(request.buildId),
            "outcome": outcome,
            "citations": grounded_citations,
            "retrievalSummary": {
                "eligibleClaims": len(contexts),
                "embeddingModel": embedding.response_model,
                "planType": "LINEAR",
                "stepCount": len(plan.steps),
                "rootEntityId": retrieval.root_entity_id,
                "candidatePathCount": retrieval.candidate_path_count,
                "rootCandidateCount": retrieval.root_candidate_count,
                "rootLinkingMethodId": retrieval.root_linking_method_id,
            },
        }
        for field in (
            "answer",
            "metrics",
            "datasets",
            "experimentalConditions",
            "qualifiers",
            "uncertainty",
        ):
            if field in generated:
                result[field] = generated[field]
        return result

    def hidden_paths(self, request: HiddenPathRequest) -> JsonObject:
        if request.maxHops > self._max_hops or request.maxPaths > self._max_paths:
            raise TraversalBudgetError("request exceeds configured traversal safety bound")
        query_text = self._repository.hidden_path_query_text(request)
        embedded = self._embeddings.embed((query_text,))
        if len(embedded.vectors) != 1:
            raise ValueError("embedding provider returned an incomplete hidden-path vector")
        result = self._repository.hidden_paths(
            request,
            embedded.vectors[0],
            embedded.response_model,
            candidate_budget=self._traversal_candidate_budget,
        )
        result["methodId"] = self._traversal_method_id
        return result

    def hidden_path_overview(self, request: HiddenPathOverviewRequest) -> JsonObject:
        if request.maxHops > self._max_hops or request.maxPaths > self._max_paths:
            raise TraversalBudgetError("request exceeds configured traversal safety bound")
        embedded = self._embeddings.embed((HIDDEN_PATH_SEMANTIC_QUERY,))
        if len(embedded.vectors) != 1:
            raise ValueError(
                "embedding provider returned an incomplete hidden-path overview vector"
            )
        result = self._repository.hidden_path_overview(
            request,
            embedded.vectors[0],
            embedded.response_model,
            candidate_budget=self._traversal_candidate_budget,
        )
        result["methodId"] = self._traversal_method_id
        return result

    def assertions(self, request: AssertionSearchRequest) -> JsonObject:
        return self._repository.search_assertions(request)

    def curate(self, request: CurationRequest) -> JsonObject:
        if request.actionType is not CurationActionType.ACCEPT_EXISTING_ASSERTION:
            return self._repository.curate(request)
        acceptance = self._repository.acceptance_embedding_input(request)
        if acceptance.replay_status is not None:
            return {"actionId": str(request.actionId), "status": acceptance.replay_status}
        embedded = self._embeddings.embed((acceptance.text,))
        if (
            embedded.response_model != acceptance.model
            or embedded.dimensions != acceptance.dimensions
            or len(embedded.vectors) != 1
            or len(embedded.vectors[0]) != acceptance.dimensions
        ):
            raise ValueError("accepted assertion embedding is incompatible with active build")
        return self._repository.curate(
            request,
            AcceptanceEmbedding(
                text=acceptance.text,
                vector=embedded.vectors[0],
                model=embedded.response_model,
            ),
        )

    def validate_finding(self, request: FindingValidityRequest) -> JsonObject:
        result = self._repository.validate_finding(request)
        result["findingId"] = str(request.findingId)
        result["checkedAt"] = datetime.now(UTC).isoformat()
        return result


def _citation_index(contexts: tuple[JsonObject, ...]) -> dict[tuple[str, str], JsonObject]:
    allowed: dict[tuple[str, str], JsonObject] = {}
    for context in contexts:
        claim_id = str(context.get("claimId", ""))
        try:
            UUID(claim_id)
        except ValueError:
            continue
        evidence = context.get("evidence", [])
        if isinstance(evidence, list):
            for item in evidence:
                if isinstance(item, dict):
                    evidence_id = str(item.get("id", ""))
                    paper_id = str(item.get("paperId", ""))
                    source_location = item.get("sourceLocation")
                    try:
                        UUID(evidence_id)
                        UUID(paper_id)
                    except ValueError:
                        continue
                    if not isinstance(source_location, dict):
                        continue
                    allowed[(claim_id, evidence_id)] = {
                        "claimId": claim_id,
                        "evidenceUnitId": evidence_id,
                        "paperId": paper_id,
                        "sourceLocation": source_location,
                    }
    return allowed


def _qa_schema() -> JsonObject:
    return {
        "name": "evidence_grounded_qa",
        "strict": True,
        "schema": {
            "type": "object",
            "properties": {
                "outcome": {
                    "type": "string",
                    "enum": ["ANSWERED", "INSUFFICIENT_EVIDENCE"],
                },
                "answer": {"type": "string"},
                "metrics": {"type": "array", "items": {"type": "string"}},
                "datasets": {"type": "array", "items": {"type": "string"}},
                "experimentalConditions": {
                    "type": "array",
                    "items": {"type": "string"},
                },
                "qualifiers": {"type": "array", "items": {"type": "string"}},
                "uncertainty": {"type": "string"},
            },
            "required": ["outcome"],
            "additionalProperties": False,
        },
    }


def _insufficient(
    request: QaRequest,
    failure_code: str,
    detail: str,
    *,
    root_entity_id: str | None = None,
    candidate_path_count: int = 0,
    root_candidate_count: int = 0,
    root_linking_method_id: str | None = None,
) -> JsonObject:
    return {
        "resultId": str(request.resultId),
        "buildId": str(request.buildId),
        "outcome": "INSUFFICIENT_EVIDENCE",
        "citations": [],
        "retrievalSummary": {
            "eligibleClaims": 0,
            "failureCode": failure_code,
            "detail": detail,
            "rootEntityId": root_entity_id,
            "candidatePathCount": candidate_path_count,
            "rootCandidateCount": root_candidate_count,
            "rootLinkingMethodId": root_linking_method_id,
        },
    }
