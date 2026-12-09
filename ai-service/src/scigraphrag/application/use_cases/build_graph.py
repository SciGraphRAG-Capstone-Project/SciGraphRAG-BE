"""Validate immutable build inputs, extract graph, embed, and import atomically."""

from scigraphrag.application.dto.graph_build_message import (
    GraphBuildCommand,
    GraphBuildManifest,
    GraphBuildOutcome,
)
from scigraphrag.bootstrap.model_provider_config import ModelProviderSettings
from scigraphrag.infrastructure.neo4j.graph_importer import Neo4jGraphImporter
from scigraphrag.infrastructure.object_storage.s3_artifact_store import S3ArtifactStore
from scigraphrag.pipeline.graph.build import GraphExtractor


class BuildGraph:
    def __init__(
        self,
        manifest_store: S3ArtifactStore,
        artifact_store: S3ArtifactStore,
        extractor: GraphExtractor,
        importer: Neo4jGraphImporter,
        models: ModelProviderSettings,
    ) -> None:
        self._manifests = manifest_store
        self._artifacts = artifact_store
        self._extractor = extractor
        self._importer = importer
        self._models = models

    def execute(self, command: GraphBuildCommand) -> GraphBuildOutcome:
        data = command.data
        manifest_value = self._manifests.get_json_verified(
            data.manifestObjectKey, data.manifestHash
        )
        manifest = GraphBuildManifest.model_validate(manifest_value)
        if (
            manifest.projectId != data.projectId
            or manifest.buildId != data.buildId
            or manifest.requestedByMemberId != data.requestedByMemberId
            or manifest.ontologyReleaseId != data.ontologyReleaseId
        ):
            raise ValueError("build command and immutable manifest lineage differ")
        self._validate_model_compatibility(manifest)
        chunks = tuple(
            self._artifacts.get_json_verified(
                paper.processing.chunkObjectKey, paper.processing.chunkSha256
            )
            for paper in manifest.papers
        )
        package = self._extractor.build(manifest, data.manifestHash, chunks)
        self._importer.import_package(package)
        eligible = sum(
            1
            for claim in package.claims
            if claim.status == "ACCEPTED" and claim.valid and claim.active
        )
        vector_complete = len(package.embeddings) == eligible
        return GraphBuildOutcome(
            projectId=data.projectId,
            jobId=data.jobId,
            buildId=data.buildId,
            manifestHash=data.manifestHash,
            artifactGatePassed=True,
            scientificGatePassed=True,
            integrityGatePassed=True,
            retrievalReadinessGatePassed=vector_complete,
            qualitySummary={
                "entities": len(package.entities),
                "claims": len(package.claims),
                "rejectedClaims": package.rejected_claim_count,
                "rejectedEntityMentions": package.rejected_entity_mention_count,
                "eligibleClaims": eligible,
                "tripleContextEmbeddings": len(package.embeddings),
                "auxiliaryEmbeddings": len(package.auxiliary_embeddings),
                "embeddingKinds": {
                    kind: sum(1 for item in package.auxiliary_embeddings if item.kind == kind)
                    for kind in ("ENTITY_PROFILE", "ENTITY_NAME", "CHUNK_TEXT")
                },
                "pipelineConfigId": package.pipeline_config_id,
            },
        )

    def _validate_model_compatibility(self, manifest: GraphBuildManifest) -> None:
        expected = {
            "llm.provider": self._models.llm.provider,
            "llm.model": self._models.llm.model,
            "llm.revision": self._models.llm.revision,
            "llm.reasoningEffort": self._models.llm.reasoning_effort or "none",
            "llm.maxOutputTokens": str(self._models.llm_max_output_tokens),
            "embedding.provider": self._models.embedding.provider,
            "embedding.model": self._models.embedding.model,
            "embedding.revision": self._models.embedding.revision,
            "embedding.dimensions": str(self._models.embedding_dimensions),
            "embedding.normalized": str(self._models.embedding_normalized).lower(),
            "embedding.metric": self._models.embedding_metric,
            "embedding.pooling": self._models.embedding_pooling,
            "embedding.maxInputTokens": str(self._models.embedding_max_input_tokens),
        }
        if manifest.pipelineConfigId != self._models.pipeline_config_id:
            raise ValueError("pipeline configuration differs from immutable worker runtime")
        if manifest.scientificConfig != expected:
            raise ValueError("model compatibility manifest differs from immutable worker runtime")
