import json
from hashlib import sha256
from typing import Any
from uuid import UUID

import pytest

from scigraphrag.application.dto.graph_build_message import GraphBuildManifest
from scigraphrag.application.dto.processing_message import ObjectReference
from scigraphrag.application.ports.outbound.model_provider import (
    EmbeddingResult,
    StructuredGenerationResult,
    TransientModelProviderError,
)
from scigraphrag.pipeline.graph.build import GraphExtractor

PROJECT_ID = UUID("10000000-0000-4000-8000-000000000001")
BUILD_ID = UUID("10000000-0000-4000-8000-000000000002")
PAPER_ID = UUID("10000000-0000-4000-8000-000000000003")
SOURCE_ID = UUID("10000000-0000-4000-8000-000000000004")
RUN_ID = UUID("10000000-0000-4000-8000-000000000005")
HASH = "a" * 64


class FakeLlm:
    def __init__(
        self,
        *,
        quote: str = "Aspirin reduces fever.",
        status: str = "ACCEPTED",
        self_loop: bool = False,
        first_entity_name: str = "Aspirin",
        first_mention_quote: str = "Aspirin",
    ) -> None:
        self.quote = quote
        self.status = status
        self.self_loop = self_loop
        self.first_entity_name = first_entity_name
        self.first_mention_quote = first_mention_quote

    def generate_structured(self, request: Any) -> StructuredGenerationResult:
        return StructuredGenerationResult(
            value={
                "entities": [
                    {
                        "localId": "e1",
                        "name": self.first_entity_name,
                        "type": "Therapeutic drug",
                        "aliases": [],
                        "mentionQuote": self.first_mention_quote,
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
                        "predicate": "Reduces",
                        "objectLocalId": "e1" if self.self_loop else "e2",
                        "evidenceQuote": self.quote,
                        "polarity": "POSITIVE",
                        "modality": "ASSERTED",
                        "context": "Adults",
                        "qualifiers": [{"name": "population", "value": "adults"}],
                        "status": self.status,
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


class FakeEmbeddings:
    def __init__(self) -> None:
        self.inputs: tuple[str, ...] = ()

    def embed(self, texts: tuple[str, ...]) -> EmbeddingResult:
        self.inputs = texts
        return EmbeddingResult(
            vectors=tuple((1.0, 0.0, 0.0) for _ in texts),
            response_model="bge-test",
            dimensions=3,
        )


class FakeCheckpointStore:
    def __init__(self) -> None:
        self.values: dict[str, dict[str, Any]] = {}

    def put_json(self, key: str, value: dict[str, Any]) -> ObjectReference:
        self.values[key] = value
        return ObjectReference(
            key=key,
            sha256="f" * 64,
            contentType="application/json",
            sizeBytes=1,
        )

    def get_json_if_exists_verified(self, key: str) -> dict[str, Any] | None:
        return self.values.get(key)


class FailSecondChunkOnceLlm(FakeLlm):
    def __init__(self) -> None:
        super().__init__()
        self.calls = 0
        self.failed = False

    def generate_structured(self, request: Any) -> StructuredGenerationResult:
        self.calls += 1
        if self.calls == 2 and not self.failed:
            self.failed = True
            raise TransientModelProviderError("rate limited")
        return super().generate_structured(request)


def _manifest() -> GraphBuildManifest:
    return GraphBuildManifest.model_validate(
        {
            "schemaVersion": 1,
            "projectId": str(PROJECT_ID),
            "buildId": str(BUILD_ID),
            "requestedByMemberId": "10000000-0000-4000-8000-000000000006",
            "ontologyReleaseId": "10000000-0000-4000-8000-000000000007",
            "ontology": {
                "releaseVersion": "medical-v1",
                "domainPath": [
                    {
                        "code": "MEDICINE",
                        "name": "Medicine",
                        "description": "Clinical and biomedical research",
                    }
                ],
                "entityTypes": [
                    {
                        "code": "DRUG",
                        "name": "Therapeutic drug",
                        "description": "A treatment substance",
                    },
                    {"code": "CONDITION", "name": "Condition", "description": None},
                ],
                "relationTypes": [
                    {
                        "code": "REDUCES",
                        "name": "Reduces",
                        "description": "Decreases an outcome",
                    }
                ],
            },
            "pipelineConfigId": "research-v1-test",
            "scientificConfig": {
                "llm.provider": "test",
                "llm.model": "qwen-test",
                "llm.revision": "1",
                "embedding.provider": "test",
                "embedding.model": "bge-test",
                "embedding.revision": "1",
                "embedding.dimensions": "3",
                "embedding.normalized": "true",
                "embedding.metric": "cosine",
                "embedding.pooling": "cls",
                "embedding.maxInputTokens": "512",
            },
            "papers": [
                {
                    "projectPaperId": "10000000-0000-4000-8000-000000000008",
                    "paperId": str(PAPER_ID),
                    "sourceId": str(SOURCE_ID),
                    "ingestionRunId": "10000000-0000-4000-8000-000000000009",
                    "objectKey": "source.pdf",
                    "sha256": "b" * 64,
                    "processing": {
                        "runId": str(RUN_ID),
                        "configId": "parse-v1",
                        "parseObjectKey": "parse.json",
                        "parseSha256": "c" * 64,
                        "chunkObjectKey": "chunk.json",
                        "chunkSha256": HASH,
                    },
                }
            ],
        }
    )


def _artifact() -> dict[str, Any]:
    artifact: dict[str, Any] = {
        "lineage": {
            "projectId": str(PROJECT_ID),
            "paperId": str(PAPER_ID),
            "sourceId": str(SOURCE_ID),
            "processingRunId": str(RUN_ID),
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
    _rehash_artifact(artifact)
    return artifact


def _two_chunk_artifact() -> dict[str, Any]:
    artifact = _artifact()
    second = dict(artifact["chunks"][0])
    second["chunkId"] = "chunk-2"
    artifact["chunks"].append(second)
    _rehash_artifact(artifact)
    return artifact


def _rehash_artifact(artifact: dict[str, Any]) -> None:
    payload = {field: value for field, value in artifact.items() if field != "artifactSha256"}
    artifact["artifactSha256"] = sha256(
        json.dumps(
            payload,
            ensure_ascii=False,
            separators=(",", ":"),
            sort_keys=True,
        ).encode("utf-8")
    ).hexdigest()


@pytest.mark.unit
def test_builds_deterministic_triple_context_and_complete_vectors() -> None:
    embeddings = FakeEmbeddings()
    extractor = GraphExtractor(FakeLlm(), embeddings, llm_max_output_tokens=1000)

    package = extractor.build(_manifest(), "d" * 64, (_artifact(),))

    assert len(package.entities) == 2
    assert {item.entity_type for item in package.entities} == {"DRUG", "CONDITION"}
    assert len(package.entity_mentions) == 2
    assert {item.evidence.text for item in package.entity_mentions} == {"Aspirin", "fever"}
    assert len(package.claims) == 1
    assert package.claims[0].predicate == "REDUCES"
    assert package.claims[0].quality == pytest.approx(0.76)
    assert package.claims[0].active is True
    assert package.evidence[0].start_offset == 100
    assert package.evidence[0].page == 2
    assert len(package.embeddings) == 1
    assert '"evidence":"Aspirin reduces fever."' in embeddings.inputs[0]


@pytest.mark.unit
def test_retry_resumes_from_first_missing_chunk_checkpoint() -> None:
    llm = FailSecondChunkOnceLlm()
    checkpoints = FakeCheckpointStore()
    extractor = GraphExtractor(
        llm,
        FakeEmbeddings(),
        llm_max_output_tokens=1000,
        checkpoint_store=checkpoints,
    )
    artifact = _two_chunk_artifact()

    with pytest.raises(TransientModelProviderError, match="rate limited"):
        extractor.build(_manifest(), "d" * 64, (artifact,))

    assert llm.calls == 2
    assert len(checkpoints.values) == 1

    package = extractor.build(_manifest(), "d" * 64, (artifact,))

    assert llm.calls == 3
    assert len(checkpoints.values) == 2
    assert len(package.claims) == 2


@pytest.mark.unit
def test_needs_review_is_visible_but_excluded_from_trusted_vector_index() -> None:
    embeddings = FakeEmbeddings()
    package = GraphExtractor(
        FakeLlm(status="NEEDS_REVIEW"), embeddings, llm_max_output_tokens=1000
    ).build(_manifest(), "d" * 64, (_artifact(),))

    assert package.claims[0].status == "NEEDS_REVIEW"
    assert package.claims[0].active is False
    assert package.embeddings == ()
    assert embeddings.inputs == ()


@pytest.mark.unit
def test_rejects_self_loop_claim_without_failing_the_build() -> None:
    embeddings = FakeEmbeddings()
    package = GraphExtractor(FakeLlm(self_loop=True), embeddings, llm_max_output_tokens=1000).build(
        _manifest(), "d" * 64, (_artifact(),)
    )

    assert len(package.entities) == 2
    assert package.claims == ()
    assert package.evidence == ()
    assert package.embeddings == ()
    assert package.rejected_claim_count == 1
    assert embeddings.inputs == ()


@pytest.mark.unit
def test_rejects_model_evidence_not_present_without_failing_the_build() -> None:
    extractor = GraphExtractor(
        FakeLlm(quote="Fabricated evidence."), FakeEmbeddings(), llm_max_output_tokens=1000
    )

    package = extractor.build(_manifest(), "d" * 64, (_artifact(),))

    assert package.claims == ()
    assert package.evidence == ()
    assert package.rejected_claim_count == 1


@pytest.mark.unit
def test_aligns_entity_and_claim_quotes_to_exact_source_text() -> None:
    llm = FakeLlm(
        first_mention_quote="ASPIRIN",
        quote="aspirin reduces fever",
    )

    package = GraphExtractor(llm, FakeEmbeddings(), llm_max_output_tokens=1000).build(
        _manifest(), "d" * 64, (_artifact(),)
    )

    assert {item.evidence.text for item in package.entity_mentions} == {"Aspirin", "fever"}
    assert package.evidence[0].text == "Aspirin reduces fever"
    assert package.evidence[0].start_offset == 100
    assert package.rejected_entity_mention_count == 0
    assert package.rejected_claim_count == 0


@pytest.mark.unit
def test_rejects_ungrounded_entity_and_dependent_claim_without_failing_build() -> None:
    llm = FakeLlm(
        first_entity_name="Ibuprofen",
        first_mention_quote="Fabricated entity mention",
    )

    package = GraphExtractor(llm, FakeEmbeddings(), llm_max_output_tokens=1000).build(
        _manifest(), "d" * 64, (_artifact(),)
    )

    assert [item.canonical_name for item in package.entities] == ["Fever"]
    assert [item.evidence.text for item in package.entity_mentions] == ["fever"]
    assert package.claims == ()
    assert package.evidence == ()
    assert package.embeddings == ()
    assert package.rejected_entity_mention_count == 1
    assert package.rejected_claim_count == 1


@pytest.mark.unit
def test_rejects_cross_project_chunk_lineage() -> None:
    artifact = _artifact()
    artifact["lineage"]["projectId"] = "10000000-0000-4000-8000-000000000099"
    _rehash_artifact(artifact)

    with pytest.raises(ValueError, match="lineage differs"):
        GraphExtractor(FakeLlm(), FakeEmbeddings(), llm_max_output_tokens=1000).build(
            _manifest(), "d" * 64, (artifact,)
        )


@pytest.mark.unit
def test_rejects_invalid_chunk_artifact_self_hash() -> None:
    artifact = _artifact()
    artifact["chunks"][0]["text"] = "Tampered content."

    with pytest.raises(ValueError, match="self-hash is invalid"):
        GraphExtractor(FakeLlm(), FakeEmbeddings(), llm_max_output_tokens=1000).build(
            _manifest(), "d" * 64, (artifact,)
        )
