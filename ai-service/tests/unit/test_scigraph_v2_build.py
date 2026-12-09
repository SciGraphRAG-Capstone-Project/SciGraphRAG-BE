from typing import Any

from tests.unit.test_graph_build_pipeline import (
    FakeCheckpointStore,
    FakeEmbeddings,
    _artifact,
    _manifest,
    _rehash_artifact,
    _two_chunk_artifact,
)

from scigraphrag.application.ports.outbound.model_provider import StructuredGenerationResult
from scigraphrag.pipeline.graph.build import GraphExtractor


class _SciGraphLlm:
    def __init__(self) -> None:
        self.stages: list[str] = []

    def generate_structured(self, request: Any) -> StructuredGenerationResult:
        stage = request.json_schema["name"]
        self.stages.append(stage)
        if stage == "scigraph_k3_ner_v2":
            value = {
                "mentions": [
                    {"surface": "Aspirin", "occurrence": 1},
                    {"surface": "fever", "occurrence": 1},
                ]
            }
        else:
            value = {
                "relations": [
                    {
                        "subject": "m1",
                        "object": "m2",
                        "relation_text": "reduces",
                        "evidence_quote": "Aspirin reduces fever.",
                        "subject_pronoun": None,
                        "object_pronoun": None,
                    }
                ]
            }
        return StructuredGenerationResult(value=value, raw_text="{}", response_model="qwen-test")


def test_v2_build_uses_two_extraction_stages_and_four_vector_families() -> None:
    manifest = _manifest().model_copy(update={"pipelineConfigId": "scigraph-v2-test"})
    llm = _SciGraphLlm()
    checkpoints = FakeCheckpointStore()
    extractor = GraphExtractor(
        llm, FakeEmbeddings(), llm_max_output_tokens=1024, checkpoint_store=checkpoints
    )

    package = extractor.build(manifest, "a" * 64, (_artifact(),))

    assert llm.stages == ["scigraph_k3_ner_v2", "scigraph_k4_openie_v3"]
    assert len(package.entities) == 2
    assert {entity.entity_type for entity in package.entities} == {""}
    assert len(package.claims) == len(package.embeddings) == 1
    assert package.claims[0].predicate == "reduces"
    assert package.claims[0].predicate_key == "reduces"
    assert len(package.auxiliary_embeddings) == 5
    assert {item.kind for item in package.auxiliary_embeddings} == {
        "ENTITY_NAME",
        "ENTITY_PROFILE",
        "CHUNK_TEXT",
    }

    extractor.build(manifest, "a" * 64, (_artifact(),))
    assert len(llm.stages) == 2
    assert len(checkpoints.values) == 2


def test_v2_merges_repeated_relation_but_retains_both_evidence_units() -> None:
    manifest = _manifest().model_copy(update={"pipelineConfigId": "scigraph-v2-test"})
    extractor = GraphExtractor(_SciGraphLlm(), FakeEmbeddings(), llm_max_output_tokens=1024)

    package = extractor.build(manifest, "a" * 64, (_two_chunk_artifact(),))

    assert len(package.claims) == 1
    assert len(package.claims[0].evidence_ids) == 2
    assert len(package.evidence) == 2
    assert sum(item.kind == "CHUNK_TEXT" for item in package.auxiliary_embeddings) == 2


def test_v2_resolves_prior_name_pronoun_in_k4_without_extra_model_stage() -> None:
    class PronounLlm(_SciGraphLlm):
        def generate_structured(self, request: Any) -> StructuredGenerationResult:
            stage = request.json_schema["name"]
            text = request.messages[-1].content
            if "It prevents pain." not in text:
                return super().generate_structured(request)
            self.stages.append(stage)
            if stage == "scigraph_k3_ner_v2":
                value = {"mentions": [{"surface": "pain", "occurrence": 1}]}
            else:
                value = {
                    "relations": [
                        {
                            "subject": "a1",
                            "object": "m1",
                            "relation_text": "prevents",
                            "evidence_quote": "It prevents pain.",
                            "subject_pronoun": "It",
                            "object_pronoun": None,
                        }
                    ]
                }
            return StructuredGenerationResult(
                value=value, raw_text="{}", response_model="qwen-test"
            )

    manifest = _manifest().model_copy(update={"pipelineConfigId": "scigraph-v2-test"})
    artifact = _artifact()
    artifact["chunks"].append(
        {
            "chunkId": "chunk-2",
            "text": "It prevents pain.",
            "startOffset": 130,
            "pageNumbers": [2],
            "sectionPath": ["Results"],
        }
    )
    _rehash_artifact(artifact)
    llm = PronounLlm()
    package = GraphExtractor(llm, FakeEmbeddings(), llm_max_output_tokens=1024).build(
        manifest, "a" * 64, (artifact,)
    )

    assert len(llm.stages) == 4
    assert len(package.claims) == 2
    assert len({claim.subject_entity_id for claim in package.claims}) == 1
    assert {claim.predicate for claim in package.claims} == {"reduces", "prevents"}
