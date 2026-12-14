"""Fail-closed configuration and composition for the private graph API."""

import os
from dataclasses import dataclass

from scigraphrag.application.use_cases.graph_research import GraphResearch
from scigraphrag.bootstrap.model_provider_config import ModelProviderSettings
from scigraphrag.infrastructure.model_providers.openai_compatible import (
    OpenAICompatibleEmbeddingProvider,
    OpenAICompatibleLlmProvider,
)
from scigraphrag.infrastructure.neo4j.graph_repository import Neo4jGraphRepository
from scigraphrag.infrastructure.object_storage.s3_artifact_store import S3ArtifactStore


@dataclass(frozen=True, slots=True)
class GraphApiSettings:
    service_token: str
    neo4j_uri: str
    neo4j_username: str
    neo4j_password: str
    neo4j_database: str
    traversal_max_hops: int
    traversal_max_paths: int
    traversal_method_id: str
    traversal_candidate_budget: int
    qa_root_linking_method_id: str
    qa_root_max_seeds: int

    @classmethod
    def from_environment(cls) -> "GraphApiSettings":
        return cls(
            service_token=_required("AI_CORE_SERVICE_TOKEN"),
            neo4j_uri=_required("AI_NEO4J_URI"),
            neo4j_username=_required("AI_NEO4J_USERNAME"),
            neo4j_password=_required("AI_NEO4J_PASSWORD"),
            neo4j_database=os.environ.get("AI_NEO4J_DATABASE", "neo4j"),
            traversal_max_hops=_positive_int("AI_GRAPH_TRAVERSAL_MAX_HOPS"),
            traversal_max_paths=_positive_int("AI_GRAPH_TRAVERSAL_MAX_PATHS"),
            traversal_method_id=_required("AI_GRAPH_TRAVERSAL_METHOD_ID"),
            traversal_candidate_budget=_positive_int("AI_GRAPH_TRAVERSAL_CANDIDATE_BUDGET"),
            qa_root_linking_method_id=os.environ.get(
                "AI_GRAPH_QA_ROOT_LINKING_METHOD_ID",
                "research-v1-verified-name-v1",
            ).strip(),
            qa_root_max_seeds=_positive_int_with_default("AI_GRAPH_QA_ROOT_MAX_SEEDS", 1),
        )


def create_graph_research() -> tuple[GraphResearch, Neo4jGraphRepository]:
    api = GraphApiSettings.from_environment()
    models = ModelProviderSettings.from_environment()
    repository = Neo4jGraphRepository.connect(
        api.neo4j_uri,
        api.neo4j_username,
        api.neo4j_password,
        api.neo4j_database,
    )
    repository.ensure_schema()
    embeddings = OpenAICompatibleEmbeddingProvider(
        models.embedding,
        dimensions=models.embedding_dimensions,
        timeout_seconds=models.request_timeout_seconds,
    )
    llm = OpenAICompatibleLlmProvider(
        models.llm,
        timeout_seconds=models.request_timeout_seconds,
        min_request_interval_seconds=models.llm_min_request_interval_seconds,
        max_attempts=models.llm_request_max_attempts,
        retry_base_seconds=models.llm_retry_base_seconds,
    )
    artifact_bucket = os.environ.get("AI_ARTIFACT_S3_BUCKET", "").strip()
    paper_artifacts = (
        S3ArtifactStore(
            bucket=artifact_bucket,
            endpoint_url=os.environ.get("AI_S3_ENDPOINT_URL") or None,
            region_name=os.environ.get("AWS_REGION") or None,
        )
        if artifact_bucket
        else None
    )
    return (
        GraphResearch(
            repository,
            embeddings,
            llm,
            max_hops=api.traversal_max_hops,
            max_paths=api.traversal_max_paths,
            traversal_method_id=api.traversal_method_id,
            traversal_candidate_budget=api.traversal_candidate_budget,
            llm_max_output_tokens=models.llm_max_output_tokens,
            qa_root_linking_method_id=api.qa_root_linking_method_id,
            qa_root_max_seeds=api.qa_root_max_seeds,
            paper_artifacts=paper_artifacts,
            research_artifacts=paper_artifacts,
            research_ollama_url=os.environ.get("AI_SCIGRAPH_OLLAMA_URL"),
            research_models=models,
        ),
        repository,
    )


def _required(name: str) -> str:
    value = os.environ.get(name, "").strip()
    if not value:
        raise RuntimeError(f"Required graph API configuration is missing: {name}")
    return value


def _positive_int(name: str) -> int:
    value = _required(name)
    try:
        parsed = int(value)
    except ValueError as error:
        raise RuntimeError(f"Graph API configuration must be an integer: {name}") from error
    if parsed < 1:
        raise RuntimeError(f"Graph API configuration must be positive: {name}")
    return parsed


def _positive_int_with_default(name: str, default: int) -> int:
    value = os.environ.get(name, str(default)).strip()
    try:
        parsed = int(value)
    except ValueError as error:
        raise RuntimeError(f"Graph API configuration must be an integer: {name}") from error
    if parsed < 1:
        raise RuntimeError(f"Graph API configuration must be positive: {name}")
    return parsed
