from typing import Any, cast
from uuid import UUID

import pytest

from scigraphrag.application.dto.graph_api import (
    CurationActionType,
    CurationRequest,
    HiddenPathOverviewRequest,
    HiddenPathRequest,
    QaRequest,
)
from scigraphrag.application.ports.outbound.graph_repository import (
    AcceptanceEmbeddingInput,
    PlanRetrievalResult,
)
from scigraphrag.application.ports.outbound.model_provider import (
    EmbeddingResult,
    StructuredGenerationResult,
)
from scigraphrag.application.use_cases.graph_research import (
    GraphResearch,
    TraversalBudgetError,
    _strip_internal_identifiers,
)
from scigraphrag.pipeline.source.artifact import JsonObject

PROJECT_ID = UUID("10000000-0000-4000-8000-000000000001")
BUILD_ID = UUID("10000000-0000-4000-8000-000000000002")
USER_ID = UUID("10000000-0000-4000-8000-000000000003")
MEMBER_ID = UUID("10000000-0000-4000-8000-000000000004")
RESULT_ID = UUID("10000000-0000-4000-8000-000000000005")
EVIDENCE_ID = "10000000-0000-4000-8000-000000000006"
CLAIM_ID = "10000000-0000-4000-8000-000000000007"


class FakeRepository:
    def __init__(self, contexts: tuple[dict[str, Any], ...]) -> None:
        self.contexts = contexts
        self.retrieval: tuple[Any, ...] | None = None
        self.accepted_embedding: Any = None

    def predicate_registry(self, project_id: UUID, build_id: UUID) -> frozenset[str]:
        return frozenset({"REDUCES"})

    def retrieve_for_qa(
        self, project_id: UUID, build_id: UUID, vector: tuple[float, ...], limit: int
    ) -> tuple[dict[str, Any], ...]:
        self.retrieval = (project_id, build_id, vector, limit)
        return self.contexts

    def retrieve_linear_plan(
        self,
        project_id: UUID,
        build_id: UUID,
        plan: Any,
        root_vector: tuple[float, ...],
        step_vectors: tuple[tuple[float, ...], ...],
        **kwargs: Any,
    ) -> PlanRetrievalResult:
        self.retrieval = (project_id, build_id, plan, root_vector, step_vectors, kwargs)
        return PlanRetrievalResult(
            self.contexts,
            "10000000-0000-4000-8000-000000000010",
            1 if self.contexts else 0,
            None if self.contexts else "NO_VALID_PATH",
            2,
            str(kwargs["root_linking_method_id"]),
        )

    def hidden_path_query_text(self, request: HiddenPathRequest) -> str:
        return "scientific connections across active graph"

    def hidden_paths(self, request: HiddenPathRequest, *args: Any, **kwargs: Any) -> dict[str, Any]:
        return {
            "resultId": str(request.resultId),
            "buildId": str(request.buildId),
            "outcome": "NO_GROUNDED_PATH",
            "paths": [],
        }

    def hidden_path_overview(
        self, request: HiddenPathOverviewRequest, *args: Any, **kwargs: Any
    ) -> dict[str, Any]:
        return {
            "resultId": str(request.resultId),
            "buildId": str(request.buildId),
            "outcome": "NO_GROUNDED_PATH",
            "paths": [],
        }

    def acceptance_embedding_input(self, request: CurationRequest) -> AcceptanceEmbeddingInput:
        return AcceptanceEmbeddingInput("triple context", "bge-test", 2)

    def curate(self, request: CurationRequest, acceptance_embedding: Any = None) -> dict[str, Any]:
        self.accepted_embedding = acceptance_embedding
        return {"actionId": str(request.actionId), "status": "APPLIED"}


class FakeEmbeddings:
    def __init__(self) -> None:
        self.calls = 0
        self.texts: tuple[str, ...] = ()

    def embed(self, texts: tuple[str, ...]) -> EmbeddingResult:
        self.calls += 1
        self.texts = texts
        return EmbeddingResult(
            vectors=tuple((0.2, 0.8) for _ in texts),
            response_model="bge-test",
            dimensions=2,
        )


class FakeLlm:
    def __init__(self, citations: list[dict[str, Any]]) -> None:
        self.citations = citations
        self.calls = 0
        self.requests: list[Any] = []

    def generate_structured(self, request: Any) -> StructuredGenerationResult:
        self.requests.append(request)
        self.calls += 1
        if self.calls == 1:
            return StructuredGenerationResult(
                value={
                    "planType": "LINEAR",
                    "rootMention": "aspirin",
                    "targetVariable": "x1",
                    "steps": [
                        {
                            "stepId": "s1",
                            "dependsOn": None,
                            "fromVariable": "x0",
                            "toVariable": "x1",
                            "semanticSearchText": "aspirin reduces fever",
                            "candidatePredicates": ["REDUCES"],
                            "direction": "OUTGOING",
                            "constraints": {
                                "targetEntityTypes": [],
                                "polarity": None,
                                "modality": None,
                                "contextTerms": [],
                            },
                        }
                    ],
                },
                raw_text="{}",
                response_model="qwen-test",
            )
        return StructuredGenerationResult(
            value=cast(
                JsonObject,
                {
                    "outcome": "ANSWERED",
                    "answer": "Aspirin reduces fever.",
                    "metrics": [],
                    "datasets": [],
                    "experimentalConditions": ["adults"],
                    "qualifiers": ["oral dose"],
                    "uncertainty": "One source claim.",
                    "citations": self.citations,
                },
            ),
            raw_text="{}",
            response_model="qwen-test",
        )


class ProjectLlm:
    def __init__(self, value: JsonObject) -> None:
        self.value = value

    def generate_structured(self, request: Any) -> StructuredGenerationResult:
        return StructuredGenerationResult(
            value=self.value,
            raw_text="{}",
            response_model="qwen-test",
        )


def _context() -> dict[str, Any]:
    return {
        "claimId": CLAIM_ID,
        "subjectEntityId": "10000000-0000-4000-8000-000000000010",
        "subjectName": "Aspirin",
        "predicate": "REDUCES",
        "objectEntityId": "10000000-0000-4000-8000-000000000011",
        "objectName": "Fever",
        "evidence": [
            {
                "id": EVIDENCE_ID,
                "paperId": "10000000-0000-4000-8000-000000000008",
                "sourceLocation": {"page": 2},
                "text": "Aspirin reduces fever.",
            }
        ],
    }


def _qa() -> QaRequest:
    return QaRequest(
        correlationId=UUID("10000000-0000-4000-8000-000000000009"),
        resultId=RESULT_ID,
        idempotencyKey="qa-idempotency-key",
        projectId=PROJECT_ID,
        requestedByUserId=USER_ID,
        requestedByMemberId=MEMBER_ID,
        buildId=BUILD_ID,
        question="Does aspirin reduce fever?",
    )


def _service(repository: FakeRepository, embeddings: FakeEmbeddings, llm: FakeLlm) -> GraphResearch:
    return GraphResearch(
        cast(Any, repository),
        embeddings,
        llm,
        max_hops=4,
        max_paths=20,
        traversal_method_id="research-v1-test",
        traversal_candidate_budget=50,
        llm_max_output_tokens=1000,
        qa_root_linking_method_id="research-v2-triple-first-v1",
        qa_root_max_seeds=2,
    )


@pytest.mark.unit
def test_project_qa_returns_only_sources_used_by_the_answer() -> None:
    used = "10000000-0000-4000-8000-000000000020"
    unused = "10000000-0000-4000-8000-000000000021"
    request = _qa().model_copy(
        update={
            "mode": "PROJECT",
            "projectContext": {
                "projectName": "GraphRAG",
                "papers": [
                    {"paperId": used, "title": "Used paper"},
                    {"paperId": unused, "title": "Unrelated paper"},
                ],
            },
        }
    )
    repository = FakeRepository(())
    embeddings = FakeEmbeddings()
    llm = ProjectLlm(
        cast(
            JsonObject,
            {
                "outcome": "ANSWERED",
                "answer": "The active build uses the cited paper.",
                "sourcePaperIds": [used],
            },
        )
    )

    result = _service(repository, embeddings, cast(Any, llm)).qa(request)

    assert result["projectSources"] == [{"paperId": used, "title": "Used paper"}]
    assert repository.retrieval is None
    assert embeddings.calls == 0


@pytest.mark.unit
def test_insufficient_project_qa_does_not_list_available_papers_as_used_sources() -> None:
    paper_id = "10000000-0000-4000-8000-000000000020"
    request = _qa().model_copy(
        update={
            "mode": "PROJECT",
            "projectContext": {
                "projectName": "GraphRAG",
                "papers": [{"paperId": paper_id, "title": "Available paper"}],
            },
        }
    )
    llm = ProjectLlm(
        cast(
            JsonObject,
            {
                "outcome": "INSUFFICIENT_EVIDENCE",
                "answer": "That information is not in this Project.",
                "sourcePaperIds": [paper_id],
            },
        )
    )

    result = _service(FakeRepository(()), FakeEmbeddings(), cast(Any, llm)).qa(request)

    assert result["projectSources"] == []


@pytest.mark.unit
def test_qa_is_grounded_in_retrieved_claims_and_embeds_query_once() -> None:
    citation = {
        "claimId": CLAIM_ID,
        "evidenceUnitId": EVIDENCE_ID,
    }
    grounded_citation = {
        **citation,
        "paperId": "10000000-0000-4000-8000-000000000008",
        "sourceLocation": {"page": 2},
    }
    repository = FakeRepository((_context(),))
    embeddings = FakeEmbeddings()

    llm = FakeLlm([citation])
    result = _service(repository, embeddings, llm).qa(_qa())

    assert result["outcome"] == "ANSWERED"
    assert result["citations"] == [grounded_citation]
    assert result["evidencePaths"] == [
        {
            "claimId": CLAIM_ID,
            "fromEntityId": "10000000-0000-4000-8000-000000000010",
            "fromEntity": "Aspirin",
            "relation": "REDUCES",
            "toEntityId": "10000000-0000-4000-8000-000000000011",
            "toEntity": "Fever",
            "evidence": _context()["evidence"],
        }
    ]
    assert result["retrievalSummary"] == {
        "eligibleClaims": 1,
        "embeddingModel": "bge-test",
        "planType": "LINEAR",
        "stepCount": 1,
        "rootEntityId": "10000000-0000-4000-8000-000000000010",
        "candidatePathCount": 1,
        "rootCandidateCount": 2,
        "rootLinkingMethodId": "research-v2-triple-first-v1",
    }
    assert embeddings.calls == 1
    assert embeddings.texts == ("aspirin", "aspirin reduces fever")
    assert repository.retrieval is not None
    assert repository.retrieval[0:2] == (PROJECT_ID, BUILD_ID)
    assert repository.retrieval[3:5] == ((0.2, 0.8), ((0.2, 0.8),))
    assert repository.retrieval[5] == {
        "embedding_model": "bge-test",
        "evidence_limit": 20,
        "candidate_budget": 50,
        "root_linking_method_id": "research-v2-triple-first-v1",
        "root_max_seeds": 2,
    }
    answer_prompt = llm.requests[1].messages[1].content
    assert "Aspirin" in answer_prompt
    assert "REDUCES" in answer_prompt
    assert "Aspirin reduces fever." in answer_prompt
    assert CLAIM_ID not in answer_prompt
    assert EVIDENCE_ID not in answer_prompt


@pytest.mark.unit
def test_qa_uses_deterministic_retrieved_citations_not_model_supplied_ids() -> None:
    bad = {
        "claimId": CLAIM_ID,
        "evidenceUnitId": "10000000-0000-4000-8000-000000000099",
    }

    result = _service(FakeRepository((_context(),)), FakeEmbeddings(), FakeLlm([bad])).qa(_qa())

    assert result["outcome"] == "ANSWERED"
    assert result["citations"] == [
        {
            "claimId": CLAIM_ID,
            "evidenceUnitId": EVIDENCE_ID,
            "paperId": "10000000-0000-4000-8000-000000000008",
            "sourceLocation": {"page": 2},
        }
    ]


@pytest.mark.unit
def test_qa_fails_closed_when_retrieved_evidence_has_no_valid_identity() -> None:
    invalid_context = {
        "claimId": CLAIM_ID,
        "evidence": [
            {
                "id": "",
                "paperId": "10000000-0000-4000-8000-000000000008",
                "sourceLocation": {"page": 2},
                "text": "Aspirin reduces fever.",
            }
        ],
    }

    result = _service(FakeRepository((invalid_context,)), FakeEmbeddings(), FakeLlm([])).qa(_qa())

    assert result["outcome"] == "INSUFFICIENT_EVIDENCE"
    assert result["citations"] == []
    assert result["retrievalSummary"]["failureCode"] == "NO_CITABLE_EVIDENCE"


@pytest.mark.unit
def test_qa_returns_truthful_insufficient_evidence_without_llm_generation() -> None:
    result = _service(FakeRepository(()), FakeEmbeddings(), FakeLlm([])).qa(_qa())

    assert result["outcome"] == "INSUFFICIENT_EVIDENCE"
    assert result["citations"] == []
    assert result["retrievalSummary"]["failureCode"] == "NO_VALID_PATH"


@pytest.mark.unit
def test_qa_summarizes_prior_session_evidence_without_replanning_the_graph() -> None:
    repository = FakeRepository(())
    embeddings = FakeEmbeddings()
    llm = FakeLlm([])
    llm.calls = 1
    request = _qa().model_copy(
        update={
            "question": (
                "ASSISTANT: Prior answer.\nCURRENT USER QUESTION: "
                "Summarize using only the evidence from this conversation."
            ),
            "conversationEvidence": [
                {
                    "claimId": CLAIM_ID,
                    "fromEntityId": "10000000-0000-4000-8000-000000000010",
                    "fromEntity": "Aspirin",
                    "relation": "REDUCES",
                    "toEntityId": "10000000-0000-4000-8000-000000000011",
                    "toEntity": "Fever",
                    "evidence": _context()["evidence"],
                }
            ],
        }
    )

    result = _service(repository, embeddings, llm).qa(request)

    assert result["outcome"] == "ANSWERED"
    assert result["retrievalSummary"]["planType"] == "SESSION_EVIDENCE_SYNTHESIS"
    assert result["retrievalSummary"]["evidenceSource"] == "PRIOR_SESSION_MESSAGES"
    assert len(result["evidencePaths"]) == 1
    assert result["evidencePaths"][0]["fromEntity"] == "Aspirin"
    assert result["evidencePaths"][0]["relation"] == "REDUCES"
    assert result["evidencePaths"][0]["toEntity"] == "Fever"
    assert embeddings.calls == 0
    assert repository.retrieval is None


@pytest.mark.unit
def test_qa_display_text_removes_internal_uuid_citations() -> None:
    assert (
        _strip_internal_identifiers(
            "Community-GraphRAG uses more storage [36baaca9-a460-403d-a9d8-434ae2495ceb]."
        )
        == "Community-GraphRAG uses more storage."
    )


@pytest.mark.unit
def test_hidden_path_fails_closed_above_explicit_runtime_bound() -> None:
    service = _service(FakeRepository(()), FakeEmbeddings(), FakeLlm([]))
    request = HiddenPathRequest(
        correlationId=UUID("10000000-0000-4000-8000-000000000009"),
        resultId=RESULT_ID,
        idempotencyKey="hidden-path-key",
        projectId=PROJECT_ID,
        requestedByUserId=USER_ID,
        requestedByMemberId=MEMBER_ID,
        buildId=BUILD_ID,
        sourceEntityId=UUID("10000000-0000-4000-8000-000000000010"),
        targetEntityId=UUID("10000000-0000-4000-8000-000000000011"),
        maxHops=5,
        maxPaths=10,
    )

    with pytest.raises(TraversalBudgetError):
        service.hidden_paths(request)


@pytest.mark.unit
def test_hidden_path_uses_compatible_query_embedding_inside_runtime_bound() -> None:
    repository = FakeRepository(())
    embeddings = FakeEmbeddings()
    service = _service(repository, embeddings, FakeLlm([]))
    request = HiddenPathRequest(
        correlationId=UUID("10000000-0000-4000-8000-000000000009"),
        resultId=RESULT_ID,
        idempotencyKey="hidden-path-key",
        projectId=PROJECT_ID,
        requestedByUserId=USER_ID,
        requestedByMemberId=MEMBER_ID,
        buildId=BUILD_ID,
        sourceEntityId=UUID("10000000-0000-4000-8000-000000000010"),
        targetEntityId=UUID("10000000-0000-4000-8000-000000000011"),
        maxHops=3,
        maxPaths=10,
    )

    result = service.hidden_paths(request)

    assert result["methodId"] == "research-v1-test"
    assert embeddings.texts == ("scientific connections across active graph",)


@pytest.mark.unit
def test_hidden_path_overview_is_bounded_and_uses_a_shared_semantic_query() -> None:
    repository = FakeRepository(())
    embeddings = FakeEmbeddings()
    service = _service(repository, embeddings, FakeLlm([]))
    request = HiddenPathOverviewRequest(
        correlationId=UUID("10000000-0000-4000-8000-000000000009"),
        resultId=RESULT_ID,
        idempotencyKey="hidden-overview-key",
        projectId=PROJECT_ID,
        requestedByUserId=USER_ID,
        requestedByMemberId=MEMBER_ID,
        buildId=BUILD_ID,
        maxHops=3,
        maxPaths=10,
    )

    result = service.hidden_path_overview(request)

    assert result["methodId"] == "research-v1-test"
    assert result["outcome"] == "NO_GROUNDED_PATH"
    assert embeddings.calls == 1
    assert embeddings.texts == ("scientific connections across active graph",)


@pytest.mark.unit
def test_accept_assertion_creates_compatible_triple_context_embedding() -> None:
    repository = FakeRepository(())
    embeddings = FakeEmbeddings()
    request = CurationRequest(
        correlationId=UUID("10000000-0000-4000-8000-000000000009"),
        actionId=UUID("10000000-0000-4000-8000-000000000012"),
        idempotencyKey="accept-assertion-key",
        projectId=PROJECT_ID,
        requestedByUserId=USER_ID,
        requestedByMemberId=MEMBER_ID,
        buildId=BUILD_ID,
        actionType=CurationActionType.ACCEPT_EXISTING_ASSERTION,
        targetId=UUID(CLAIM_ID),
        reason="Scientific validation completed",
    )

    result = _service(repository, embeddings, FakeLlm([])).curate(request)

    assert result["status"] == "APPLIED"
    assert repository.accepted_embedding.text == "triple context"
    assert repository.accepted_embedding.vector == (0.2, 0.8)
    assert repository.accepted_embedding.model == "bge-test"
