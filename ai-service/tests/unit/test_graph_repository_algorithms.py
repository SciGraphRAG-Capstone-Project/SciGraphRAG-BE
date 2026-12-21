from collections.abc import Iterator
from typing import Any
from uuid import UUID

import pytest

from scigraphrag.application.dto.graph_api import HiddenPathRequest
from scigraphrag.application.ports.outbound.graph_repository import GraphValidationError
from scigraphrag.infrastructure.neo4j.graph_repository import (
    Neo4jGraphRepository,
    _assertion,
    _decode_cursor,
    _graph_assertion,
    _hidden_path_score,
    _jaro_winkler,
    _normalized_name,
    _overview_connectivity_score,
    _retrieval_context,
)
from scigraphrag.pipeline.retrieval.planning import CompiledStep, Direction


class _Result:
    def __init__(self, rows: list[dict[str, Any]]) -> None:
        self._rows = rows

    def __iter__(self) -> Iterator[dict[str, Any]]:
        return iter(self._rows)

    def single(self, *, strict: bool = False) -> dict[str, Any]:
        assert strict
        return self._rows[0]


class _Session:
    def __init__(self, compatibility_rows: list[dict[str, Any]]) -> None:
        self.calls = 0
        self.compatibility_rows = compatibility_rows

    def __enter__(self) -> "_Session":
        return self

    def __exit__(self, *_args: Any) -> None:
        return None

    def run(self, _query: str, **_params: Any) -> _Result:
        self.calls += 1
        return _Result([{"found": 1}]) if self.calls == 1 else _Result(self.compatibility_rows)


class _Driver:
    def __init__(self, compatibility_rows: list[dict[str, Any]] | None = None) -> None:
        self.session_instance = _Session(compatibility_rows or [])

    def session(self, *, database: str) -> _Session:
        assert database == "neo4j"
        return self.session_instance


class _RootSession:
    def __init__(self) -> None:
        self.calls = 0

    def __enter__(self) -> "_RootSession":
        return self

    def __exit__(self, *_args: Any) -> None:
        return None

    def run(self, _query: str, **_params: Any) -> _Result:
        self.calls += 1
        if self.calls == 1:
            return _Result([{"id": "root-b"}, {"id": "root-a"}, {"id": "root-c"}])
        return _Result(
            [
                {
                    "id": "root-c",
                    "name": "Knowledge Graphs",
                    "aliases": [],
                    "claimScore": 0.95,
                    "nameCos": 1.0,
                },
                {
                    "id": "root-a",
                    "name": "Knowledge Graphs",
                    "aliases": [],
                    "claimScore": 0.80,
                    "nameCos": 1.0,
                },
            ]
        )


class _RootDriver:
    def __init__(self) -> None:
        self.session_instance = _RootSession()

    def session(self, *, database: str) -> _RootSession:
        assert database == "neo4j"
        return self.session_instance


@pytest.mark.unit
def test_root_name_normalization_and_jaro_winkler_are_deterministic() -> None:
    assert _normalized_name("  Aspirin   Therapy ") == "aspirin therapy"
    assert _jaro_winkler("aspirin", "aspirin") == 1.0
    assert _jaro_winkler("", "aspirin") == 0.0
    assert _jaro_winkler("aspirin", "asprin") > 0.82
    assert _jaro_winkler("aspirin", "zinc") < 0.82


@pytest.mark.unit
def test_retrieval_context_normalizes_raw_neo4j_evidence_for_citations() -> None:
    claim_id = "10000000-0000-4000-8000-000000000001"
    evidence_id = "10000000-0000-4000-8000-000000000002"
    paper_id = "10000000-0000-4000-8000-000000000003"
    processing_id = "10000000-0000-4000-8000-000000000004"

    result = _retrieval_context(
        {
            "claimId": claim_id,
            "predicate": "REDUCES",
            "evidence": [
                {
                    "evidenceId": evidence_id,
                    "paperId": paper_id,
                    "processingVersionId": processing_id,
                    "page": 2,
                    "section": "Results",
                    "startOffset": 10,
                    "endOffset": 42,
                    "text": "Aspirin reduces fever.",
                    "checksum": "a" * 64,
                }
            ],
        }
    )

    assert result is not None
    assert result["evidence"] == [
        {
            "id": evidence_id,
            "paperId": paper_id,
            "processingVersionId": processing_id,
            "sourceLocation": {
                "page": 2,
                "section": "Results",
                "startOffset": 10,
                "endOffset": 42,
            },
            "text": "Aspirin reduces fever.",
            "checksum": "a" * 64,
        }
    ]


@pytest.mark.unit
def test_retrieval_context_rejects_missing_or_invalid_evidence_identity() -> None:
    assert _retrieval_context({"claimId": "not-a-uuid", "evidence": []}) is None
    assert (
        _retrieval_context(
            {
                "claimId": "10000000-0000-4000-8000-000000000001",
                "evidence": [{"evidenceId": ""}],
            }
        )
        is None
    )


@pytest.mark.unit
def test_worklist_and_evidence_assertions_use_their_distinct_contracts() -> None:
    raw = {
        "claimId": "10000000-0000-4000-8000-000000000001",
        "buildId": "10000000-0000-4000-8000-000000000002",
        "subjectEntityId": "10000000-0000-4000-8000-000000000003",
        "predicate": "REDUCES",
        "objectEntityId": "10000000-0000-4000-8000-000000000004",
        "quality": 0.8,
        "status": "ACCEPTED",
        "valid": True,
        "active": True,
        "qualifiersJson": '{"population":"adults"}',
        "evidence": [
            {
                "evidenceId": "10000000-0000-4000-8000-000000000005",
                "paperId": "10000000-0000-4000-8000-000000000006",
                "processingVersionId": "10000000-0000-4000-8000-000000000007",
                "page": 2,
                "text": "Aspirin reduces fever.",
                "checksum": "b" * 64,
            }
        ],
    }

    worklist = _graph_assertion(raw)
    evidence_response = _assertion(raw)

    assert set(worklist) == {
        "assertionId",
        "subjectEntityId",
        "predicate",
        "objectEntityId",
        "status",
        "valid",
        "active",
        "qualifiers",
        "evidence",
    }
    assert worklist["assertionId"] == raw["claimId"]
    assert worklist["predicate"] == "REDUCES"
    assert worklist["qualifiers"] == {"population": "adults"}
    assert set(evidence_response) == {
        "id",
        "buildId",
        "subjectEntityId",
        "relationType",
        "objectEntityId",
        "rankingScore",
        "status",
        "valid",
        "active",
        "qualifiers",
        "evidence",
    }
    assert evidence_response["id"] == raw["claimId"]
    assert evidence_response["relationType"] == "REDUCES"


@pytest.mark.unit
def test_triple_first_root_linking_ranks_duplicate_exact_names_and_bounds_seeds() -> None:
    repository = Neo4jGraphRepository(_RootDriver())  # type: ignore[arg-type]
    step = CompiledStep(
        step_id="s1",
        from_variable="x0",
        to_variable="x1",
        semantic_search_text="knowledge graphs improve explanations",
        candidate_predicates=("IMPROVES",),
        direction=Direction.OUTGOING,
        target_entity_types=(),
        polarity=None,
        modality=None,
        context_terms=(),
    )

    roots, failure = repository._resolve_roots(
        UUID("10000000-0000-4000-8000-000000000001"),
        UUID("10000000-0000-4000-8000-000000000002"),
        "Knowledge Graphs",
        (0.1, 0.9),
        step,
        (0.2, 0.8),
        "bge-test",
        2,
        "research-v2-triple-first-v1",
        2,
    )

    assert failure is None
    assert roots == ("root-c", "root-a")


@pytest.mark.unit
def test_legacy_root_linking_still_abstains_on_duplicate_exact_names() -> None:
    repository = Neo4jGraphRepository(_RootDriver())  # type: ignore[arg-type]
    step = CompiledStep(
        step_id="s1",
        from_variable="x0",
        to_variable="x1",
        semantic_search_text="knowledge graphs improve explanations",
        candidate_predicates=("IMPROVES",),
        direction=Direction.OUTGOING,
        target_entity_types=(),
        polarity=None,
        modality=None,
        context_terms=(),
    )

    roots, failure = repository._resolve_roots(
        UUID("10000000-0000-4000-8000-000000000001"),
        UUID("10000000-0000-4000-8000-000000000002"),
        "Knowledge Graphs",
        (0.1, 0.9),
        step,
        (0.2, 0.8),
        "bge-test",
        2,
        "research-v1-verified-name-v1",
        1,
    )

    assert roots == ()
    assert failure == "AMBIGUOUS_SEED_ENTITY"


@pytest.mark.unit
def test_root_linking_uses_build_scoped_names_when_vector_index_has_old_dimensions() -> None:
    class NameSession(_RootSession):
        def __init__(self) -> None:
            super().__init__()
            self.queries: list[str] = []

        def run(self, query: str, **_params: Any) -> _Result:
            self.queries.append(query)
            if len(self.queries) == 1:
                return _Result([])
            if len(self.queries) == 2:
                return _Result([])
            return _Result(
                [
                    {"id": "scinets", "name": "SciNets", "aliases": []},
                    {"id": "other", "name": "GraphRAG", "aliases": []},
                ]
            )

    driver = _RootDriver()
    driver.session_instance = NameSession()
    repository = Neo4jGraphRepository(driver)  # type: ignore[arg-type]
    step = CompiledStep(
        step_id="s1",
        from_variable="x0",
        to_variable="x1",
        semantic_search_text="SciNets",
        candidate_predicates=("IMPROVES",),
        direction=Direction.ANY,
        target_entity_types=(),
        polarity=None,
        modality=None,
        context_terms=(),
    )

    roots, failure = repository._resolve_roots(
        UUID("10000000-0000-4000-8000-000000000001"),
        UUID("10000000-0000-4000-8000-000000000002"),
        "SciNet",
        (0.1, 0.9),
        step,
        (0.1, 0.9),
        "embedding-model",
        1536,
        "research-v2-triple-first-v1",
        1,
    )

    assert roots == ("scinets",)
    assert failure is None
    assert all("db.index.vector" not in query for query in driver.session_instance.queries)


@pytest.mark.unit
def test_hidden_path_cursor_is_versioned_and_fail_closed() -> None:
    assert _decode_cursor(None) == 0
    assert _decode_cursor("v1:20") == 20

    for unsupported in ("20", "v2:20", "v1:-1", "v1:value"):
        with pytest.raises(GraphValidationError, match="unsupported hidden-path cursor"):
            _decode_cursor(unsupported)


@pytest.mark.unit
def test_hidden_path_score_is_absolute_and_scope_independent() -> None:
    record = {
        "resourceFlow": 3.0,
        "semanticScores": [0.8, 0.6],
        "quality": 0.9,
    }

    assert _hidden_path_score(record) == pytest.approx(0.7625)


@pytest.mark.unit
def test_overview_connectivity_rewards_well_connected_paths_without_flow() -> None:
    record = {"entityIds": ["a", "b", "c"], "quality": 1.0}
    high = _overview_connectivity_score(record, {"a": 40, "b": 30, "c": 20})
    low = _overview_connectivity_score(record, {"a": 4, "b": 3, "c": 2})

    assert high > low
    assert high == pytest.approx(0.25 + 0.75 * ((0.8 + 0.75 + 2 / 3) / 3))
    assert (
        _overview_connectivity_score({**record, "quality": 0.5}, {"a": 40, "b": 30, "c": 20}) < high
    )


@pytest.mark.unit
def test_hidden_path_without_eligible_embeddings_is_truthful_empty_result() -> None:
    project_id = UUID("10000000-0000-4000-8000-000000000001")
    build_id = UUID("10000000-0000-4000-8000-000000000002")
    request = HiddenPathRequest(
        correlationId=UUID("10000000-0000-4000-8000-000000000003"),
        resultId=UUID("10000000-0000-4000-8000-000000000004"),
        idempotencyKey="hidden-no-eligible-claims",
        projectId=project_id,
        requestedByUserId=UUID("10000000-0000-4000-8000-000000000005"),
        requestedByMemberId=UUID("10000000-0000-4000-8000-000000000006"),
        buildId=build_id,
        sourceEntityId=UUID("10000000-0000-4000-8000-000000000007"),
        targetEntityId=UUID("10000000-0000-4000-8000-000000000008"),
        maxHops=4,
        maxPaths=20,
    )
    repository = Neo4jGraphRepository(_Driver())  # type: ignore[arg-type]

    result = repository.hidden_paths(
        request,
        (0.0,) * 768,
        "@cf/baai/bge-base-en-v1.5",
        candidate_budget=100,
    )

    assert result == {
        "resultId": str(request.resultId),
        "buildId": str(build_id),
        "outcome": "NO_GROUNDED_PATH",
        "paths": [],
        "hasMore": False,
    }


@pytest.mark.unit
def test_hidden_path_with_inconsistent_embedding_signatures_fails_closed() -> None:
    request = HiddenPathRequest(
        correlationId=UUID("10000000-0000-4000-8000-000000000003"),
        resultId=UUID("10000000-0000-4000-8000-000000000004"),
        idempotencyKey="hidden-inconsistent-embeddings",
        projectId=UUID("10000000-0000-4000-8000-000000000001"),
        requestedByUserId=UUID("10000000-0000-4000-8000-000000000005"),
        requestedByMemberId=UUID("10000000-0000-4000-8000-000000000006"),
        buildId=UUID("10000000-0000-4000-8000-000000000002"),
        sourceEntityId=UUID("10000000-0000-4000-8000-000000000007"),
        targetEntityId=UUID("10000000-0000-4000-8000-000000000008"),
        maxHops=4,
        maxPaths=20,
    )
    repository = Neo4jGraphRepository(  # type: ignore[arg-type]
        _Driver(
            [
                {"model": "bge-a", "dimension": 768},
                {"model": "bge-b", "dimension": 768},
            ]
        )
    )

    with pytest.raises(GraphValidationError, match="inconsistent Triple Context"):
        repository.hidden_paths(
            request,
            (0.0,) * 768,
            "bge-a",
            candidate_budget=100,
        )
