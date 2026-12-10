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
from scigraphrag.pipeline.graph.research_build import build_pdf_with_scigraph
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


@pytest.mark.unit
def test_project_pdf_runs_original_k0_k8_and_projects_product_graph(tmp_path) -> None:
    source = _manifest()
    pins = {**source.scientificConfig, "embedding.dimensions": "768"}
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

    artifact = build_pdf_with_scigraph(
        manifest,
        (parsed,),
        tmp_path / "artifact",
        ollama_url="http://localhost:11434",
        encoder=_Encoder(),  # type: ignore[arg-type]
        transport=transport,
        lemmatizer=LookupLemmatizer(),
    )
    package = project_research_artifact(manifest, "a" * 64, artifact, (parsed,))

    assert not replies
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
            vector = np.zeros(768, dtype=np.float32)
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
    )
    assert answer["outcome"] == "ANSWERED"
    assert answer["answer"] == "fever"
    assert answer["retrievalSummary"]["variant"] == "sg_triple"
    assert answer["citations"][0]["paperId"] == str(paper.paperId)
    assert not online_replies
