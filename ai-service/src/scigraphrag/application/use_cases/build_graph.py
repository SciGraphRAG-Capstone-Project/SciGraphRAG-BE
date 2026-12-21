"""Validate immutable build inputs, extract graph, embed, and import atomically."""

import re
from collections.abc import Callable
from contextlib import nullcontext
from pathlib import Path
from tempfile import TemporaryDirectory

from scigraph.io.artifact import Artifact, load_artifact
from scigraphrag.application.dto.graph_build_message import (
    GraphBuildCommand,
    GraphBuildManifest,
    GraphBuildOutcome,
)
from scigraphrag.bootstrap.model_provider_config import ModelProviderSettings
from scigraphrag.infrastructure.neo4j.graph_importer import Neo4jGraphImporter
from scigraphrag.infrastructure.object_storage.s3_artifact_store import S3ArtifactStore
from scigraphrag.pipeline.graph.build import GraphExtractor
from scigraphrag.pipeline.graph.pipeline_selection import is_full_scigraph_pipeline
from scigraphrag.pipeline.graph.research_bundle import (
    bundle_research_artifact,
    research_bundle_key,
    restore_research_artifact,
)
from scigraphrag.pipeline.graph.research_package import project_research_artifact
from scigraphrag.pipeline.source.artifact import JsonObject


class BuildGraph:
    def __init__(
        self,
        manifest_store: S3ArtifactStore,
        artifact_store: S3ArtifactStore,
        extractor: GraphExtractor,
        importer: Neo4jGraphImporter,
        models: ModelProviderSettings,
        research_builder: Callable[[GraphBuildManifest, tuple[JsonObject, ...], Path], Artifact]
        | None = None,
        build_work_dir: Path | None = None,
    ) -> None:
        self._manifests = manifest_store
        self._artifacts = artifact_store
        self._extractor = extractor
        self._importer = importer
        self._models = models
        self._research_builder = research_builder
        self._build_work_dir = build_work_dir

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
        if data.reuseArtifactFromBuildId is not None and not is_full_scigraph_pipeline(
            manifest.pipelineConfigId
        ):
            raise ValueError("K8 artifact reuse requires the full SciGraph pipeline")
        if is_full_scigraph_pipeline(manifest.pipelineConfigId):
            if self._research_builder is None:
                raise ValueError("full SciGraph runtime is not configured")
            parsed = tuple(
                self._artifacts.get_json_verified(
                    paper.processing.parseObjectKey, paper.processing.parseSha256
                )
                for paper in manifest.papers
            )
            work_context = (
                nullcontext(str(self._persistent_work_directory(manifest, data.manifestHash)))
                if self._build_work_dir is not None
                else TemporaryDirectory(prefix="scigraph-full-")
            )
            with work_context as temporary:
                directory = Path(temporary) / "artifact"
                key = research_bundle_key(manifest.projectId, manifest.buildId)
                saved = self._artifacts.get_json_if_exists_verified(key)
                if saved is None and data.reuseArtifactFromBuildId is not None:
                    source_id = data.reuseArtifactFromBuildId
                    source_key = research_bundle_key(manifest.projectId, source_id)
                    saved = self._artifacts.get_json_if_exists_verified(source_key)
                    if saved is None:
                        raise ValueError("completed source K8 artifact is unavailable")
                    source_hash = saved.get("manifestHash")
                    if (
                        not isinstance(source_hash, str)
                        or re.fullmatch(r"[0-9a-f]{64}", source_hash) is None
                    ):
                        raise ValueError("source K8 artifact has no valid manifest reference")
                    source_manifest = GraphBuildManifest.model_validate(
                        self._manifests.get_json_verified(
                            f"projects/{manifest.projectId}/builds/{source_id}/input-manifest.json",
                            source_hash,
                        )
                    )
                    if source_manifest.buildId != source_id or (
                        source_manifest.model_dump(exclude={"buildId", "requestedByMemberId"})
                        != manifest.model_dump(exclude={"buildId", "requestedByMemberId"})
                    ):
                        raise ValueError("source K8 artifact inputs differ from new build")
                    restore_research_artifact(
                        saved, directory, manifest.projectId, source_id, source_hash
                    )
                    artifact = load_artifact(directory)
                elif saved is not None:
                    restore_research_artifact(
                        saved, directory, manifest.projectId, manifest.buildId, data.manifestHash
                    )
                    artifact = load_artifact(directory)
                else:
                    artifact = self._research_builder(manifest, parsed, directory)
                package = project_research_artifact(manifest, data.manifestHash, artifact, parsed)
                if saved is None or saved.get("buildId") != str(manifest.buildId):
                    bundle = bundle_research_artifact(
                        directory, manifest.projectId, manifest.buildId, data.manifestHash
                    )
                    self._artifacts.put_json(key, bundle)
        else:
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

    def _persistent_work_directory(self, manifest: GraphBuildManifest, manifest_hash: str) -> Path:
        assert self._build_work_dir is not None
        directory = self._build_work_dir / str(manifest.buildId)
        directory.mkdir(parents=True, exist_ok=True)
        marker = directory / "manifest-hash"
        if marker.exists():
            if marker.read_text(encoding="ascii") != manifest_hash:
                raise ValueError("persistent build cache belongs to a different manifest")
        else:
            marker.write_text(manifest_hash, encoding="ascii")
        return directory

    def _validate_model_compatibility(self, manifest: GraphBuildManifest) -> None:
        if is_full_scigraph_pipeline(manifest.pipelineConfigId):
            if manifest.pipelineConfigId != self._models.pipeline_config_id:
                raise ValueError("pipeline configuration differs from immutable worker runtime")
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
