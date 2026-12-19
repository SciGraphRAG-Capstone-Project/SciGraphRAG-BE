"""Full research K0-K8 build over a Project PDF source with fake model calls."""

import json
from typing import Any
from uuid import uuid4

import numpy as np
import pytest
from tests.unit.test_graph_build_pipeline import _manifest

from scigraph.online.config import OnlineConfig, prepare_run
from scigraph.online.scope import load_scope
from scigraph.text.lemma import LookupLemmatizer
from scigraphrag.application.dto.graph_api import QaRequest
from scigraphrag.application.use_cases.research_qa import run_research_qa
from scigraphrag.bootstrap.model_provider_config import ModelEndpointSettings, ModelProviderSettings
from scigraphrag.pipeline.graph.research_build import (
    build_pdf_with_scigraph,
    llm_cache_directory,
)
from scigraphrag.pipeline.graph.research_bundle import bundle_research_artifact
from scigraphrag.pipeline.graph.research_package import project_research_artifact


class _Encoder:
    model_id = "bge-test"
    revision = "1"
    dimension = 768

    def encode(self, texts: list[str]) -> np.ndarray:
        vectors = np.zeros((len(texts), self.dimension), dtype=np.float32)
        vectors[:, 0] = 1.0
        return vectors

    def count_tokens(self, texts: list[str]) -> list[int]:
        return [len(text.split()) + 2 for text in texts]


def test_rebuild_cache_is_shared_only_with_matching_project_and_model(tmp_path) -> None:
    manifest = _manifest()
    root = tmp_path / "shared"
    original = llm_cache_directory(manifest, tmp_path / "first", root)
    same_inputs = manifest.model_copy(update={"buildId": uuid4()})
    assert llm_cache_directory(same_inputs, tmp_path / "second", root) == original

    other_model = manifest.model_copy(
        update={"scientificConfig": {**manifest.scientificConfig, "llm.revision": "new-revision"}}
    )
    assert llm_cache_directory(other_model, tmp_path / "second", root) != original
    assert (
        llm_cache_directory(
            manifest.model_copy(update={"projectId": uuid4()}), tmp_path / "second", root
        )
        != original
    )


@pytest.mark.unit
@pytest.mark.parametrize("dimension", [768, 1536])
def test_project_pdf_runs_original_k0_k8_and_projects_product_graph(tmp_path, dimension) -> None:
    source = _manifest()
    pins = {**source.scientificConfig, "embedding.dimensions": str(dimension)}
    models = None
    if dimension == 1536:
        pins.update(
            {
                "llm.provider": "openai",
                "llm.model": "product-llm",
                "llm.revision": "product-1",
                "embedding.provider": "openai",
                "embedding.model": "product-embedding",
                "embedding.revision": "product-1",
            }
        )
        models = ModelProviderSettings(
            pipeline_config_id="scigraph-v3-full-test",
            llm=ModelEndpointSettings(
                "openai", "https://example.test/v1", "test", "product-llm", "product-1"
            ),
            embedding=ModelEndpointSettings(
                "openai", "https://example.test/v1", "test", "product-embedding", "product-1"
            ),
            embedding_dimensions=dimension,
            embedding_normalized=True,
            embedding_metric="cosine",
            embedding_pooling="mean",
            embedding_max_input_tokens=8192,
            request_timeout_seconds=10,
            llm_max_output_tokens=4096,
        )
    manifest = source.model_copy(
        update={"pipelineConfigId": "scigraph-v3-full-test", "scientificConfig": pins}
    )
    paper = manifest.papers[0]
    text = "Aspirin reduces fever."
    parsed: dict[str, Any] = {
        "lineage": {
            "projectId": str(manifest.projectId),
            "paperId": str(paper.paperId),
            "sourceId": str(paper.sourceId),
            "processingRunId": str(paper.processing.runId),
        },
        "sourceSha256": paper.sha256,
        "referenceText": text,
        "elements": [
            {
                "label": "title",
                "text": "Aspirin trial",
                "startOffset": 0,
                "endOffset": len(text),
                "pageNumbers": [1],
            }
        ],
    }
    replies = [
        {
            "mentions": [
                {"mention_id": "m1", "surface_form": "Aspirin", "occurrence": 1},
                {"mention_id": "m2", "surface_form": "fever", "occurrence": 1},
            ]
        },
        {
            "relations": [
                {
                    "relation_id": "r1",
                    "subject": "m1",
                    "subject_pronoun": None,
                    "relation_text": "reduces",
                    "object": "m2",
                    "object_pronoun": None,
                    "evidence_quote": text,
                }
            ]
        },
    ]

    def transport(_payload: dict[str, Any], _timeout: float) -> dict[str, Any]:
        return {"message": {"content": json.dumps(replies.pop(0))}}

    test_encoder = type(
        "Encoder",
        (_Encoder,),
        {
            "dimension": dimension,
            "model_id": pins["embedding.model"],
            "revision": pins["embedding.revision"],
        },
    )()
    artifact = build_pdf_with_scigraph(
        manifest,
        (parsed,),
        tmp_path / "artifact",
        ollama_url="http://localhost:11434",
        encoder=test_encoder,  # type: ignore[arg-type]
        transport=transport,
        lemmatizer=LookupLemmatizer(),
        models=models,
        cache_root=tmp_path / "shared-llm-cache",
    )
    package = project_research_artifact(manifest, "a" * 64, artifact, (parsed,))

    assert not replies
    rebuilt = build_pdf_with_scigraph(
        manifest.model_copy(update={"buildId": uuid4()}),
        (parsed,),
        tmp_path / "rebuilt-artifact",
        ollama_url="http://localhost:11434",
        encoder=test_encoder,  # type: ignore[arg-type]
        transport=transport,
        lemmatizer=LookupLemmatizer(),
        models=models,
        cache_root=tmp_path / "shared-llm-cache",
    )
    assert len(rebuilt.claims) == len(artifact.claims)
    assert not replies  # K3/K4 responses came from the shared cache.
    assert len(artifact.chunks) == 1
    assert len(artifact.claims) == len(package.claims) == 1
    assert artifact.claims[0].predicate_key == package.claims[0].predicate_key
    assert package.evidence[0].paper_id == paper.paperId
    assert len(package.embeddings) == 1
    online = OnlineConfig.model_validate(
        {
            "kg": {"artifact_dirs": [str(artifact.directory)], "vector_backend": "memory"},
            "llm": {"model": pins["llm.model"]},
            "embedding": {
                "model": pins["embedding.model"],
                "revision": pins["embedding.revision"],
            },
        }
    )
    prepare_run(online)
    scope = load_scope(online)
    assert scope.kg.counts()["claims"] == 1

    class Store:
        def get_json_if_exists_verified(self, _key: str) -> dict[str, Any]:
            return bundle_research_artifact(
                artifact.directory, manifest.projectId, manifest.buildId, "a" * 64
            )

    class QueryEncoder:
        def encode(self, _text: str, instruction: str | None = None) -> np.ndarray:
            vector = np.zeros(dimension, dtype=np.float32)
            vector[0] = 1.0
            return vector

    plan = {
        "plan_type": "LINEAR",
        "answer_variable": "?x",
        "steps": [
            {
                "step_id": "s1",
                "source_entity_mention": "Aspirin",
                "relation_text": "reduces",
                "target_variable": "?x",
                "depends_on": [],
                "answer_kind": "entity",
                "semantic_search_text": "Aspirin reduces ?x",
            }
        ],
    }
    online_replies = [json.dumps(plan), "fever"]

    def online_transport(_payload: dict[str, Any], _timeout: float) -> dict[str, Any]:
        return {"message": {"content": online_replies.pop(0)}}

    qa = QaRequest(
        correlationId=uuid4(),
        projectId=manifest.projectId,
        requestedByUserId=uuid4(),
        requestedByMemberId=uuid4(),
        buildId=manifest.buildId,
        resultId=uuid4(),
        idempotencyKey="research-qa-1",
        question="What does Aspirin reduce?",
    )
    answer = run_research_qa(
        qa,
        Store(),  # type: ignore[arg-type]
        ollama_url="http://localhost:11434",
        encoder=QueryEncoder(),
        transport=online_transport,
        models=models,
    )
    assert answer["outcome"] == "ANSWERED"
    assert answer["answer"].startswith("fever")
    assert answer["evidencePaths"] == []
    assert answer["retrievalSummary"]["variant"] == "sg_triple"
    assert answer["citations"][0]["paperId"] == str(paper.paperId)
    assert not online_replies
