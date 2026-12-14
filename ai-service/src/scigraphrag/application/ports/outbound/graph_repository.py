"""Persistence port for build-scoped scientific graph research."""

from dataclasses import dataclass
from typing import Protocol
from uuid import UUID

from scigraphrag.application.dto.graph_api import (
    AssertionSearchRequest,
    CurationRequest,
    EvidenceRequest,
    FindingValidityRequest,
    GraphQueryRequest,
    HiddenPathOverviewRequest,
    HiddenPathRequest,
    JsonObject,
)
from scigraphrag.pipeline.retrieval.planning import CompiledPlan


@dataclass(frozen=True, slots=True)
class GraphPathCandidate:
    root_entity_id: str
    root_name: str
    target_entity_id: str
    target_name: str
    claim_ids: tuple[str, ...]
    predicate_keys: tuple[str, ...]
    score: float
    target_aliases: tuple[str, ...] = ()


@dataclass(frozen=True, slots=True)
class PlanRetrievalResult:
    contexts: tuple[JsonObject, ...]
    root_entity_id: str | None
    candidate_path_count: int
    failure_code: str | None = None
    root_candidate_count: int = 0
    root_linking_method_id: str | None = None
    paths: tuple[GraphPathCandidate, ...] = ()


@dataclass(frozen=True, slots=True)
class AcceptanceEmbeddingInput:
    text: str
    model: str
    dimensions: int
    replay_status: str | None = None


@dataclass(frozen=True, slots=True)
class AcceptanceEmbedding:
    text: str
    vector: tuple[float, ...]
    model: str


class GraphScopeNotFoundError(RuntimeError):
    """Raised when the exact Project/build scope is absent."""


class GraphConflictError(RuntimeError):
    """Raised for immutable identity or idempotency conflicts."""


class GraphValidationError(RuntimeError):
    """Raised when a requested graph effect violates scientific invariants."""


class GraphRepository(Protocol):
    def pipeline_config_id(self, project_id: UUID, build_id: UUID) -> str: ...

    def qa_path_contexts(
        self, project_id: UUID, build_id: UUID, claim_ids: list[str]
    ) -> tuple[JsonObject, ...]: ...

    def query(self, request: GraphQueryRequest) -> JsonObject: ...

    def evidence(self, request: EvidenceRequest) -> JsonObject: ...

    def retrieve_for_qa(
        self, project_id: UUID, build_id: UUID, query_vector: tuple[float, ...], limit: int
    ) -> tuple[JsonObject, ...]: ...

    def predicate_registry(self, project_id: UUID, build_id: UUID) -> frozenset[str]: ...

    def match_scigraph_predicates(
        self,
        project_id: UUID,
        build_id: UUID,
        relation_text: str,
        query_vector: tuple[float, ...],
        embedding_model: str,
        limit: int,
    ) -> tuple[str, ...]: ...

    def recover_scigraph_claims(
        self,
        project_id: UUID,
        build_id: UUID,
        query_vector: tuple[float, ...],
        embedding_model: str,
        limit: int,
    ) -> tuple[JsonObject, ...]: ...

    def retrieve_linear_plan(
        self,
        project_id: UUID,
        build_id: UUID,
        plan: CompiledPlan,
        root_vector: tuple[float, ...],
        step_vectors: tuple[tuple[float, ...], ...],
        *,
        embedding_model: str,
        evidence_limit: int,
        candidate_budget: int,
        root_linking_method_id: str = "research-v1-verified-name-v1",
        root_max_seeds: int = 1,
        question_vector: tuple[float, ...] | None = None,
    ) -> PlanRetrievalResult: ...

    def hidden_path_query_text(self, request: HiddenPathRequest) -> str: ...

    def hidden_paths(
        self,
        request: HiddenPathRequest,
        query_vector: tuple[float, ...],
        embedding_model: str,
        *,
        candidate_budget: int,
    ) -> JsonObject: ...

    def hidden_path_overview(
        self,
        request: HiddenPathOverviewRequest,
        query_vector: tuple[float, ...],
        embedding_model: str,
        *,
        candidate_budget: int,
    ) -> JsonObject: ...

    def search_assertions(self, request: AssertionSearchRequest) -> JsonObject: ...

    def acceptance_embedding_input(self, request: CurationRequest) -> AcceptanceEmbeddingInput: ...

    def curate(
        self,
        request: CurationRequest,
        acceptance_embedding: AcceptanceEmbedding | None = None,
    ) -> JsonObject: ...

    def validate_finding(self, request: FindingValidityRequest) -> JsonObject: ...
