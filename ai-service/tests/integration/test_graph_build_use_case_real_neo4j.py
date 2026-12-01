import json
import os
from hashlib import sha256
from typing import Any
from uuid import uuid4

import pytest
from neo4j import GraphDatabase

from scigraphrag.application.dto.graph_build_message import GraphBuildCommand
from scigraphrag.application.ports.outbound.model_provider import (
    EmbeddingResult,
    StructuredGenerationResult,
)
from scigraphrag.application.use_cases.build_graph import BuildGraph
from scigraphrag.bootstrap.model_provider_config import (
    ModelEndpointSettings,
    ModelProviderSettings,
)
from scigraphrag.infrastructure.neo4j.graph_importer import Neo4jGraphImporter
from scigraphrag.pipeline.graph.build import GraphExtractor


class _Store:
    def __init__(self, manifest: dict[str, Any], artifact: dict[str, Any]) -> None:
        self._manifest = manifest
        self._artifact = artifact

    def get_json_verified(self, key: str, digest: str) -> dict[str, Any]:
        return self._manifest if key.endswith("input-manifest.json") else self._artifact


class _Llm:
    def generate_structured(self, request: Any) -> StructuredGenerationResult:
        return StructuredGenerationResult(
            value={
                "entities": [
                    {
                        "localId": "e1",
                        "name": "Aspirin",
                        "type": "DRUG",
                        "aliases": [],
                        "mentionQuote": "Aspirin",
                    },
                    {
                        "localId": "e2",
                        "name": "Fever",
                        "type": "CONDITION",
                        "aliases": [],
                        "mentionQuote": "fever",
                    },
                ],
                "claims": [
                    {
                        "localId": "c1",
                        "subjectLocalId": "e1",
                        "predicate": "REDUCES",
                        "objectLocalId": "e2",
                        "evidenceQuote": "Aspirin reduces fever.",
                        "polarity": "POSITIVE",
                        "modality": "ASSERTED",
                        "context": "Adults",
                        "qualifiers": [{"name": "population", "value": "adults"}],
                        "status": "ACCEPTED",
                        "judge": {
                            "grammar": 0.8,
                            "attribution": 0.6,
                            "evidence": 0.9,
                            "context": 0.7,
                        },
                    }
                ],
            },
            raw_text="{}",
            response_model="qwen-test",
        )


class _Embeddings:
    def embed(self, texts: tuple[str, ...]) -> EmbeddingResult:
        return EmbeddingResult(
            vectors=tuple((1.0,) + (0.0,) * 767 for _ in texts),
            response_model="bge-test",
            dimensions=768,
        )


def _models() -> ModelProviderSettings:
    return ModelProviderSettings(
        pipeline_config_id="research-v1-integration",
        llm=ModelEndpointSettings("test", "https://invalid", "secret", "qwen-test", "1"),
        embedding=ModelEndpointSettings("test", "https://invalid", "secret", "bge-test", "1"),
        embedding_dimensions=768,
        embedding_normalized=True,
        embedding_metric="cosine",
        embedding_pooling="cls",
        embedding_max_input_tokens=512,
        request_timeout_seconds=10,
        llm_max_output_tokens=1000,
    )


@pytest.mark.integration
def test_verified_build_use_case_creates_retrieval_ready_real_neo4j_index() -> None:
    if os.environ.get("AI_GRAPH_INTEGRATION") != "1":
        pytest.skip("set AI_GRAPH_INTEGRATION=1 for real Neo4j graph integration")
    project_id, build_id, paper_id, source_id, run_id = (uuid4() for _ in range(5))
    member_id, ontology_id, job_id = (uuid4() for _ in range(3))
    manifest_hash = "b" * 64
    artifact = {
        "lineage": {
            "projectId": str(project_id),
            "paperId": str(paper_id),
            "sourceId": str(source_id),
            "processingRunId": str(run_id),
        },
        "chunks": [
            {
                "chunkId": "chunk-1",
                "text": "Aspirin reduces fever.",
                "startOffset": 100,
                "pageNumbers": [2],
                "sectionPath": ["Results"],
            }
        ],
    }
    chunk_hash = sha256(
        json.dumps(
            artifact,
            ensure_ascii=False,
            separators=(",", ":"),
            sort_keys=True,
        ).encode("utf-8")
    ).hexdigest()
    artifact["artifactSha256"] = chunk_hash
    pins = {
        "llm.provider": "test",
        "llm.model": "qwen-test",
        "llm.revision": "1",
        "llm.reasoningEffort": "none",
        "llm.maxOutputTokens": "1000",
        "embedding.provider": "test",
        "embedding.model": "bge-test",
        "embedding.revision": "1",
        "embedding.dimensions": "768",
        "embedding.normalized": "true",
        "embedding.metric": "cosine",
        "embedding.pooling": "cls",
        "embedding.maxInputTokens": "512",
    }
    manifest = {
        "schemaVersion": 1,
        "projectId": str(project_id),
        "buildId": str(build_id),
        "requestedByMemberId": str(member_id),
        "ontologyReleaseId": str(ontology_id),
        "pipelineConfigId": "research-v1-integration",
        "scientificConfig": pins,
        "papers": [
            {
                "projectPaperId": str(uuid4()),
                "paperId": str(paper_id),
                "sourceId": str(source_id),
                "ingestionRunId": str(uuid4()),
                "objectKey": "source.pdf",
                "sha256": "c" * 64,
                "processing": {
                    "runId": str(run_id),
                    "configId": "parse-v1",
                    "parseObjectKey": "parse.json",
                    "parseSha256": "d" * 64,
                    "chunkObjectKey": "chunk.json",
                    "chunkSha256": chunk_hash,
                },
            }
        ],
    }
    command = GraphBuildCommand.model_validate(
        {
            "messageId": str(uuid4()),
            "messageType": "BUILD_GRAPH",
            "schemaVersion": 1,
            "occurredAt": "2026-11-27T00:00:00Z",
            "producer": "core-platform-service",
            "correlationId": str(uuid4()),
            "causationId": None,
            "aggregateId": str(build_id),
            "idempotencyKey": f"build:{build_id}",
            "data": {
                "projectId": str(project_id),
                "jobId": str(job_id),
                "buildId": str(build_id),
                "paperManifestId": str(uuid4()),
                "ontologyReleaseId": str(ontology_id),
                "requestedByMemberId": str(member_id),
                "manifestObjectKey": (
                    f"projects/{project_id}/builds/{build_id}/input-manifest.json"
                ),
                "manifestHash": manifest_hash,
            },
        }
    )
    driver = GraphDatabase.driver(
        os.environ["AI_NEO4J_URI"],
        auth=(os.environ["AI_NEO4J_USERNAME"], os.environ["AI_NEO4J_PASSWORD"]),
    )
    database = os.environ.get("AI_NEO4J_DATABASE", "neo4j")
    importer = Neo4jGraphImporter(driver, database, embedding_dimensions=768)
    try:
        importer.ensure_schema()
        store = _Store(manifest, artifact)
        outcome = BuildGraph(
            store,  # type: ignore[arg-type]
            store,  # type: ignore[arg-type]
            GraphExtractor(_Llm(), _Embeddings(), llm_max_output_tokens=1000),
            importer,
            _models(),
        ).execute(command)

        assert outcome.artifactGatePassed is True
        assert outcome.scientificGatePassed is True
        assert outcome.integrityGatePassed is True
        assert outcome.retrievalReadinessGatePassed is True
        with driver.session(database=database) as session:
            record = session.run(
                "MATCH (build:GraphBuild {projectId: $projectId, buildId: $buildId}), "
                "(embedding:TripleContextEmbedding {projectId: $projectId, "
                "buildId: $buildId}) RETURN build.status AS status, "
                "count(embedding) AS embeddings, embedding.model AS model",
                projectId=str(project_id),
                buildId=str(build_id),
            ).single(strict=True)
        assert dict(record) == {"status": "READY", "embeddings": 1, "model": "bge-test"}
    finally:
        with driver.session(database=database) as session:
            session.run(
                "MATCH (node {projectId: $projectId}) DETACH DELETE node",
                projectId=str(project_id),
            ).consume()
        driver.close()
