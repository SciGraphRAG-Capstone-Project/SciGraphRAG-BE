"""Evidence-grounded graph research use cases."""

import json
import logging
import re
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
from scigraphrag.application.use_cases.project_paper_context import (
    VerifiedArtifactReader,
    prepare_project_papers,
)
from scigraphrag.bootstrap.model_provider_config import ModelProviderSettings
from scigraphrag.infrastructure.object_storage.s3_artifact_store import S3ArtifactStore
from scigraphrag.pipeline.graph.pipeline_selection import is_full_scigraph_pipeline
from scigraphrag.pipeline.retrieval.planning import (
    QueryPlanError,
    compile_query_plan,
    query_plan_schema,
)
from scigraphrag.pipeline.source.artifact import JsonValue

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
        paper_artifacts: VerifiedArtifactReader | None = None,
        research_artifacts: S3ArtifactStore | None = None,
        research_ollama_url: str | None = None,
        research_models: ModelProviderSettings | None = None,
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
        self._paper_artifacts = paper_artifacts
        self._research_artifacts = research_artifacts
        self._research_ollama_url = research_ollama_url
        self._research_models = research_models

    def query(self, request: GraphQueryRequest) -> JsonObject:
        return self._repository.query(request)

    def evidence(self, request: EvidenceRequest) -> JsonObject:
        return self._repository.evidence(request)

    def qa(self, request: QaRequest) -> JsonObject:
        if request.mode == "PROJECT":
            return self._answer_from_project_context(request)
        config_id = getattr(self._repository, "pipeline_config_id", None)
        if callable(config_id) and is_full_scigraph_pipeline(
            config_id(request.projectId, request.buildId)
        ):
            if self._research_artifacts is None or (
                not self._research_ollama_url and self._research_models is None
            ):
                raise ValueError("full SciGraph online runtime is not configured")
            from scigraphrag.application.use_cases.research_qa import run_research_qa

            return run_research_qa(
                request,
                self._research_artifacts,
                ollama_url=self._research_ollama_url or "",
                models=self._research_models,
                graph_repository=self._repository,
            )
        if callable(config_id) and config_id(request.projectId, request.buildId).startswith(
            "scigraph-v2-"
        ):
            return self._qa_scigraph_v2(request)
        conversation_contexts = _conversation_contexts(request.conversationEvidence)
        if conversation_contexts and _is_conversation_synthesis(request.question):
            return self._answer_from_contexts(
                request,
                conversation_contexts,
                {
                    "eligibleClaims": len(conversation_contexts),
                    "planType": "SESSION_EVIDENCE_SYNTHESIS",
                    "stepCount": len(conversation_contexts),
                    "candidatePathCount": len(conversation_contexts),
                    "evidenceSource": "PRIOR_SESSION_MESSAGES",
                },
            )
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
            if conversation_contexts:
                return self._answer_from_contexts(
                    request,
                    conversation_contexts,
                    {
                        "eligibleClaims": len(conversation_contexts),
                        "planType": "SESSION_EVIDENCE_FALLBACK",
                        "stepCount": len(conversation_contexts),
                        "candidatePathCount": len(conversation_contexts),
                        "evidenceSource": "PRIOR_SESSION_MESSAGES",
                        "plannerFailure": "INVALID_QUERY_PLAN",
                    },
                )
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
            if conversation_contexts:
                return self._answer_from_contexts(
                    request,
                    conversation_contexts,
                    {
                        "eligibleClaims": len(conversation_contexts),
                        "planType": "SESSION_EVIDENCE_FALLBACK",
                        "stepCount": len(conversation_contexts),
                        "candidatePathCount": len(conversation_contexts),
                        "evidenceSource": "PRIOR_SESSION_MESSAGES",
                        "plannerFailure": retrieval.failure_code or "NO_GROUNDED_PATH",
                    },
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
        return self._answer_from_contexts(
            request,
            contexts,
            {
                "eligibleClaims": len(contexts),
                "embeddingModel": embedding.response_model,
                "planType": "LINEAR",
                "stepCount": len(plan.steps),
                "rootEntityId": retrieval.root_entity_id,
                "candidatePathCount": retrieval.candidate_path_count,
                "rootCandidateCount": retrieval.root_candidate_count,
                "rootLinkingMethodId": retrieval.root_linking_method_id,
            },
        )

    def _qa_scigraph_v2(self, request: QaRequest) -> JsonObject:
        from scigraphrag.application.use_cases.scigraph_qa import run_scigraph_qa

        return run_scigraph_qa(
            request,
            repository=self._repository,
            embeddings=self._embeddings,
            llm=self._llm,
            max_hops=self._max_hops,
            candidate_budget=self._traversal_candidate_budget,
            max_output_tokens=self._llm_max_output_tokens,
            answer_from_contexts=self._answer_from_contexts,
        )

    def _answer_from_project_context(self, request: QaRequest) -> JsonObject:
        if not request.projectContext:
            return _insufficient(
                request,
                "PROJECT_CONTEXT_UNAVAILABLE",
                "No authoritative Project metadata was supplied.",
            )
        project_context, paper_excerpts = prepare_project_papers(
            request.projectContext, request.question, self._paper_artifacts
        )
        generated = self._llm.generate_structured(
            StructuredGenerationRequest(
                messages=(
                    ChatMessage(
                        role="system",
                        content=(
                            "Answer questions about the current research Project and every Paper "
                            "in its Library using only the supplied Project metadata and verified "
                            "Paper excerpts. inActiveBuild marks whether a Library Paper was used "
                            "in the active build. This mode does not inspect or infer "
                            "scientific graph relations. Paper abstracts may support a high-level "
                            "description, but detailed scientific claims require the provided "
                            "verified excerpts. Metadata alone does not prove Paper content. "
                            "If the question is outside this Project, or the supplied context "
                            "lacks the answer, return "
                            "INSUFFICIENT_EVIDENCE with a short helpful explanation; do not list "
                            "unrelated papers merely because they are available. Return only the "
                            "paper IDs that were directly needed for the answer in "
                            "sourcePaperIds, and return an empty list when insufficient or when "
                            "the answer only uses Project/build metadata. Never put internal UUIDs "
                            "in the prose answer. Refer to cited papers by title."
                        ),
                    ),
                    ChatMessage(
                        role="user",
                        content=(
                            f"Question: {request.question}\nProject context: "
                            f"{json.dumps(project_context, ensure_ascii=False)}\n"
                            "Relevant Paper excerpts: "
                            f"{json.dumps(paper_excerpts, ensure_ascii=False)}"
                        ),
                    ),
                ),
                json_schema=_project_qa_schema(),
                max_output_tokens=self._llm_max_output_tokens,
            )
        ).value
        outcome = generated.get("outcome")
        if outcome not in {"ANSWERED", "INSUFFICIENT_EVIDENCE"}:
            raise ValueError("LLM response has an unsupported QA outcome")
        papers = project_context.get("papers", [])
        allowed_sources = (
            {
                str(item.get("paperId")): item
                for item in papers
                if isinstance(item, dict) and item.get("paperId")
            }
            if isinstance(papers, list)
            else {}
        )
        selected_ids = generated.get("sourcePaperIds", [])
        selected_sources = (
            [allowed_sources[value] for value in selected_ids if value in allowed_sources]
            if outcome == "ANSWERED" and isinstance(selected_ids, list)
            else []
        )
        for source in selected_sources:
            matched: list[JsonValue] = [
                excerpt
                for excerpt in paper_excerpts
                if excerpt.get("paperId") == source.get("paperId")
            ]
            if matched:
                source["excerpts"] = matched
        result: JsonObject = {
            "resultId": str(request.resultId),
            "buildId": str(request.buildId),
            "outcome": outcome,
            "citations": [],
            "evidencePaths": [],
            "retrievalSummary": {
                "planType": "PROJECT_CONTEXT",
                "evidenceSource": "PROJECT_LIBRARY_AND_VERIFIED_PAPER_CHUNKS",
            },
            "projectSources": selected_sources,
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

    def _answer_from_contexts(
        self,
        request: QaRequest,
        contexts: tuple[JsonObject, ...],
        retrieval_summary: JsonObject,
    ) -> JsonObject:
        grounded = json.dumps(
            _llm_grounding_contexts(contexts), ensure_ascii=False, separators=(",", ":")
        )
        computed_line = (
            "\nComputed graph result: "
            + json.dumps(
                {
                    key: retrieval_summary.get(key)
                    for key in ("computedStatus", "computedAnswer", "computedTrace")
                    if key in retrieval_summary
                },
                ensure_ascii=False,
            )
            if retrieval_summary.get("pipeline") == "scigraph-v2"
            else ""
        )
        generated = self._llm.generate_structured(
            StructuredGenerationRequest(
                messages=(
                    ChatMessage(
                        role="system",
                        content=(
                            "Answer only from the supplied evidence-backed graph paths. State the "
                            "conclusion, then explain how the named entities, relations and "
                            "original evidence text support it. Preserve metrics, datasets, "
                            "conditions, qualifiers and uncertainty. Never expose internal UUIDs "
                            "or generate "
                            "bracketed citation identifiers; the application attaches source "
                            "citations separately. If support is insufficient, return that outcome."
                        ),
                    ),
                    ChatMessage(
                        role="user",
                        content=(
                            f"Question: {request.question}\n"
                            f"Grounded claims: {grounded}{computed_line}"
                        ),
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
                candidate_path_count=int(retrieval_summary.get("candidatePathCount", 0)),
            )
        result: JsonObject = {
            "resultId": str(request.resultId),
            "buildId": str(request.buildId),
            "outcome": outcome,
            "citations": grounded_citations,
            "retrievalSummary": retrieval_summary,
            "evidencePaths": _public_evidence_paths(contexts),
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
        if isinstance(result.get("answer"), str):
            result["answer"] = _strip_internal_identifiers(str(result["answer"]))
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


def _conversation_contexts(values: list[JsonObject]) -> tuple[JsonObject, ...]:
    contexts: list[JsonObject] = []
    for value in values:
        claim_id = str(value.get("claimId", ""))
        evidence = value.get("evidence")
        try:
            UUID(claim_id)
        except ValueError:
            continue
        if not isinstance(evidence, list) or not evidence:
            continue
        valid_evidence = []
        for item in evidence:
            if not isinstance(item, dict):
                continue
            try:
                UUID(str(item.get("id", "")))
                UUID(str(item.get("paperId", "")))
            except ValueError:
                continue
            if isinstance(item.get("sourceLocation"), dict) and item.get("text"):
                valid_evidence.append(item)
        if valid_evidence:
            contexts.append({**value, "evidence": valid_evidence})
    return tuple(contexts)


def _llm_grounding_contexts(contexts: tuple[JsonObject, ...]) -> list[JsonObject]:
    grounded: list[JsonObject] = []
    for index, context in enumerate(contexts, start=1):
        claim_details = {
            key: context[key]
            for key in ("polarity", "modality", "qualifiers", "qualifiersJson", "quality")
            if context.get(key) is not None
        }
        evidence = []
        for source_number, item in enumerate(context.get("evidence", []), start=1):
            if not isinstance(item, dict):
                continue
            evidence.append(
                {
                    "sourceNumber": source_number,
                    "originalText": item.get("text", ""),
                    "sourceLocation": item.get("sourceLocation", {}),
                }
            )
        grounded.append(
            {
                "hopNumber": index,
                "fromEntity": context.get("subjectName")
                or context.get("fromEntity")
                or "Unknown entity",
                "relation": context.get("predicate") or context.get("relation") or "RELATED_TO",
                "toEntity": context.get("objectName")
                or context.get("toEntity")
                or "Unknown entity",
                "claimDetails": claim_details,
                "evidence": evidence,
            }
        )
    return grounded


_UUID_PATTERN_TEXT = r"\b[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}\b"
_UUID_PATTERN = re.compile(_UUID_PATTERN_TEXT, re.IGNORECASE)


def _strip_internal_identifiers(value: str) -> str:
    without_bracketed_ids = re.sub(
        rf"\s*\[\s*{_UUID_PATTERN_TEXT}\s*\]", "", value, flags=re.IGNORECASE
    )
    without_ids = _UUID_PATTERN.sub("", without_bracketed_ids)
    return re.sub(r"[ \t]{2,}", " ", without_ids).strip()


def _is_conversation_synthesis(question: str) -> bool:
    current_question = question.rsplit("CURRENT USER QUESTION:", maxsplit=1)[-1]
    normalized = current_question.casefold()
    return any(
        phrase in normalized
        for phrase in (
            "summarize",
            "summarise",
            "using only the evidence",
            "from this conversation",
            "previous conclusion",
            "evidence already discussed",
        )
    )


def _public_evidence_paths(contexts: tuple[JsonObject, ...]) -> list[JsonObject]:
    paths: list[JsonObject] = []
    for context in contexts:
        paths.append(
            {
                "claimId": context.get("claimId"),
                "fromEntityId": context.get("subjectEntityId") or context.get("fromEntityId"),
                "fromEntity": context.get("subjectName")
                or context.get("fromEntity")
                or context.get("subjectEntityId"),
                "relation": context.get("predicate") or context.get("relation") or "RELATED_TO",
                "toEntityId": context.get("objectEntityId") or context.get("toEntityId"),
                "toEntity": context.get("objectName")
                or context.get("toEntity")
                or context.get("objectEntityId"),
                "evidence": context.get("evidence", []),
            }
        )
    return paths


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
            "required": [
                "outcome",
                "answer",
                "metrics",
                "datasets",
                "experimentalConditions",
                "qualifiers",
                "uncertainty",
            ],
            "additionalProperties": False,
        },
    }


def _project_qa_schema() -> JsonObject:
    schema = _qa_schema()
    properties = schema["schema"]["properties"]
    if isinstance(properties, dict):
        properties["sourcePaperIds"] = {
            "type": "array",
            "items": {"type": "string"},
        }
    required = schema["schema"]["required"]
    if isinstance(required, list):
        required.append("sourcePaperIds")
    return {
        **schema,
        "name": "project_context_qa",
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
