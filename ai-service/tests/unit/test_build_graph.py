from copy import deepcopy
from dataclasses import replace
from typing import Any, cast

import pytest

from scigraphrag.application.dto.graph_build_message import GraphBuildCommand
from scigraphrag.application.use_cases.build_graph import BuildGraph
from scigraphrag.bootstrap.model_provider_config import (
    ModelEndpointSettings,
    ModelProviderSettings,
)
from scigraphrag.pipeline.graph.build import BuildGraphPackage

HASH = "a" * 64
PROJECT_ID = "10000000-0000-4000-8000-000000000004"
BUILD_ID = "10000000-0000-4000-8000-000000000003"


def _models() -> ModelProviderSettings:
    return ModelProviderSettings(
        pipeline_config_id="research-v1-test",
        llm=ModelEndpointSettings("test", "https://test.invalid", "secret", "qwen", "1"),
        embedding=ModelEndpointSettings("test", "https://test.invalid", "secret", "bge", "1"),
        embedding_dimensions=3,
        embedding_normalized=True,
        embedding_metric="cosine",
        embedding_pooling="cls",
        embedding_max_input_tokens=512,
        request_timeout_seconds=10,
        llm_max_output_tokens=1000,
    )


def _pins() -> dict[str, str]:
    return {
        "llm.provider": "test",
        "llm.model": "qwen",
        "llm.revision": "1",
        "llm.reasoningEffort": "none",
        "llm.maxOutputTokens": "1000",
        "embedding.provider": "test",
        "embedding.model": "bge",
        "embedding.revision": "1",
        "embedding.dimensions": "3",
        "embedding.normalized": "true",
        "embedding.metric": "cosine",
        "embedding.pooling": "cls",
        "embedding.maxInputTokens": "512",
    }


def _command() -> GraphBuildCommand:
    return GraphBuildCommand.model_validate(
        {
            "messageId": "10000000-0000-4000-8000-000000000001",
            "messageType": "BUILD_GRAPH",
            "schemaVersion": 1,
            "occurredAt": "2026-11-27T00:00:00Z",
            "producer": "core-platform-service",
            "correlationId": "10000000-0000-4000-8000-000000000002",
            "causationId": None,
            "aggregateId": BUILD_ID,
            "idempotencyKey": "build-key",
            "data": {
                "projectId": PROJECT_ID,
                "jobId": "10000000-0000-4000-8000-000000000005",
                "buildId": BUILD_ID,
                "paperManifestId": "10000000-0000-4000-8000-000000000006",
                "ontologyReleaseId": "10000000-0000-4000-8000-000000000007",
                "requestedByMemberId": "10000000-0000-4000-8000-000000000008",
                "manifestObjectKey": f"projects/{PROJECT_ID}/builds/{BUILD_ID}/input-manifest.json",
                "manifestHash": HASH,
            },
        }
    )


def _manifest(*, pins: dict[str, str] | None = None) -> dict[str, Any]:
    return {
        "schemaVersion": 1,
        "projectId": PROJECT_ID,
        "buildId": BUILD_ID,
        "requestedByMemberId": "10000000-0000-4000-8000-000000000008",
        "ontologyReleaseId": "10000000-0000-4000-8000-000000000007",
        "pipelineConfigId": "research-v1-test",
        "scientificConfig": pins or _pins(),
        "papers": [
            {
                "projectPaperId": "10000000-0000-4000-8000-000000000009",
                "paperId": "10000000-0000-4000-8000-000000000010",
                "sourceId": "10000000-0000-4000-8000-000000000011",
                "ingestionRunId": "10000000-0000-4000-8000-000000000012",
                "objectKey": "source.pdf",
                "sha256": "b" * 64,
                "processing": {
                    "runId": "10000000-0000-4000-8000-000000000013",
                    "configId": "parse-v1",
                    "parseObjectKey": "parse.json",
                    "parseSha256": "c" * 64,
                    "chunkObjectKey": "chunk.json",
                    "chunkSha256": "d" * 64,
                },
            }
        ],
    }


class FakeStore:
    def __init__(self, manifest: dict[str, Any]) -> None:
        self.manifest = manifest
        self.requests: list[tuple[str, str]] = []

    def get_json_verified(self, key: str, digest: str) -> dict[str, Any]:
        self.requests.append((key, digest))
        return self.manifest if key.endswith("input-manifest.json") else {"chunks": []}


class FakeExtractor:
    def build(self, manifest: Any, digest: str, chunks: Any) -> BuildGraphPackage:
        return BuildGraphPackage(
            manifest.projectId,
            manifest.buildId,
            digest,
            manifest.pipelineConfigId,
            (),
            (),
            (),
            (),
            dict(manifest.scientificConfig),
        )


class FakeImporter:
    def __init__(self) -> None:
        self.imported = 0

    def import_package(self, package: BuildGraphPackage) -> bool:
        self.imported += 1
        return True


@pytest.mark.unit
def test_validates_manifest_and_emits_all_strict_build_gates() -> None:
    store, importer = FakeStore(_manifest()), FakeImporter()
    use_case = BuildGraph(
        cast(Any, store),
        cast(Any, store),
        cast(Any, FakeExtractor()),
        cast(Any, importer),
        _models(),
    )

    outcome = use_case.execute(_command())

    assert outcome.artifactGatePassed is True
    assert outcome.scientificGatePassed is True
    assert outcome.integrityGatePassed is True
    assert outcome.retrievalReadinessGatePassed is True
    assert importer.imported == 1
    assert len(store.requests) == 2


@pytest.mark.unit
def test_rejects_model_pin_drift_before_reading_chunk_artifacts() -> None:
    pins = _pins()
    pins["embedding.revision"] = "different"
    store = FakeStore(_manifest(pins=pins))
    use_case = BuildGraph(
        cast(Any, store),
        cast(Any, store),
        cast(Any, FakeExtractor()),
        cast(Any, FakeImporter()),
        _models(),
    )

    with pytest.raises(ValueError, match="model compatibility"):
        use_case.execute(_command())

    assert len(store.requests) == 1


@pytest.mark.unit
@pytest.mark.parametrize("config_id", ["scigraph-v3-full-test", "prod-graph-gpt6-luna-v1"])
def test_full_scigraph_build_uses_parse_artifact_and_publishes_k8_bundle(
    monkeypatch: Any, config_id: str
) -> None:
    manifest = _manifest()
    manifest["pipelineConfigId"] = config_id
    models = replace(_models(), pipeline_config_id=config_id)

    class ResearchStore(FakeStore):
        def __init__(self) -> None:
            super().__init__(manifest)
            self.uploaded: list[tuple[str, dict[str, Any]]] = []

        def put_json(self, key: str, value: dict[str, Any]) -> None:
            self.uploaded.append((key, value))

        def get_json_if_exists_verified(self, _key: str) -> None:
            return None

    store, importer = ResearchStore(), FakeImporter()
    builder_calls: list[Any] = []

    def research_builder(_manifest: Any, parsed: Any, _directory: Any) -> object:
        builder_calls.append(parsed)
        return object()

    monkeypatch.setattr(
        "scigraphrag.application.use_cases.build_graph.project_research_artifact",
        lambda manifest, digest, _artifact, _parsed: FakeExtractor().build(manifest, digest, ()),
    )
    monkeypatch.setattr(
        "scigraphrag.application.use_cases.build_graph.bundle_research_artifact",
        lambda *_args: {"format": "test"},
    )
    use_case = BuildGraph(
        cast(Any, store),
        cast(Any, store),
        cast(Any, FakeExtractor()),
        cast(Any, importer),
        models,
        research_builder=cast(Any, research_builder),
    )

    outcome = use_case.execute(_command())

    assert outcome.artifactGatePassed
    assert builder_calls == [({"chunks": []},)]
    assert len(store.requests) == 2
    assert store.requests[1][0] == "parse.json"
    assert store.uploaded[0][0].endswith("/scigraph-full/artifact.json")
    assert importer.imported == 1


@pytest.mark.unit
@pytest.mark.parametrize("source_matches", [True, False])
def test_rebuild_reuses_verified_k8_without_running_extraction(
    monkeypatch: Any, source_matches: bool
) -> None:
    source_id = "10000000-0000-4000-8000-000000000099"
    config_id = "prod-graph-gpt6-luna-v1"
    new_manifest = _manifest()
    new_manifest["pipelineConfigId"] = config_id
    old_manifest = deepcopy(new_manifest)
    old_manifest["buildId"] = source_id
    if not source_matches:
        old_manifest["papers"][0]["sha256"] = "f" * 64

    class RebuildStore(FakeStore):
        def __init__(self) -> None:
            super().__init__(new_manifest)
            self.uploaded: list[str] = []

        def get_json_verified(self, key: str, digest: str) -> dict[str, Any]:
            self.requests.append((key, digest))
            if key.endswith("input-manifest.json"):
                return old_manifest if source_id in key else new_manifest
            return {"chunks": []}

        def get_json_if_exists_verified(self, key: str) -> dict[str, Any] | None:
            if source_id in key:
                return {"manifestHash": "b" * 64, "buildId": source_id}
            return None

        def put_json(self, key: str, _value: dict[str, Any]) -> None:
            self.uploaded.append(key)

    command_value = _command().model_dump(mode="json")
    command_value["messageType"] = "REBUILD_GRAPH"
    command_value["data"]["reuseArtifactFromBuildId"] = source_id
    command = GraphBuildCommand.model_validate(command_value)
    builder_calls: list[int] = []
    restored: list[str] = []
    monkeypatch.setattr(
        "scigraphrag.application.use_cases.build_graph.restore_research_artifact",
        lambda _bundle, _directory, _project_id, old_build_id, _hash: restored.append(
            str(old_build_id)
        ),
    )
    monkeypatch.setattr(
        "scigraphrag.application.use_cases.build_graph.load_artifact", lambda _directory: object()
    )
    monkeypatch.setattr(
        "scigraphrag.application.use_cases.build_graph.project_research_artifact",
        lambda manifest, digest, _artifact, _parsed: FakeExtractor().build(manifest, digest, ()),
    )
    monkeypatch.setattr(
        "scigraphrag.application.use_cases.build_graph.bundle_research_artifact",
        lambda *_args: {"format": "test"},
    )
    store, importer = RebuildStore(), FakeImporter()
    use_case = BuildGraph(
        cast(Any, store),
        cast(Any, store),
        cast(Any, FakeExtractor()),
        cast(Any, importer),
        replace(_models(), pipeline_config_id=config_id),
        research_builder=lambda *_args: builder_calls.append(1),
    )

    if not source_matches:
        with pytest.raises(ValueError, match="inputs differ"):
            use_case.execute(command)
        assert not restored and not store.uploaded and importer.imported == 0
    else:
        assert use_case.execute(command).artifactGatePassed
        assert restored == [source_id]
        assert len(store.uploaded) == 1
        assert store.uploaded[0].endswith(f"/{BUILD_ID}/scigraph-full/artifact.json")
        assert importer.imported == 1
    assert not builder_calls
