"""The research K8 artifact projects into the product graph without re-extraction."""

from pathlib import Path

import numpy as np
import pytest
from tests.unit.test_graph_build_pipeline import _manifest

from scigraph.io.artifact import Artifact
from scigraph.models import Chunk, Claim, Embedding, Entity, Evidence, Source
from scigraphrag.pipeline.graph.research_package import project_research_artifact


@pytest.mark.unit
def test_research_artifact_projects_claim_evidence_and_four_vector_families() -> None:
    manifest = _manifest().model_copy(update={"pipelineConfigId": "scigraph-v3-full-test"})
    paper = manifest.papers[0]
    text = "Aspirin reduces fever."
    source = Source(
        source_id="SRC1",
        dataset="pdf",
        title="Aspirin trial",
        text=text,
        text_sha256="a" * 64,
        record_ids=[str(paper.paperId)],
    )
    chunk = Chunk(
        chunk_id="CHK1",
        source_id="SRC1",
        start=0,
        end=len(text),
        sentence_ids=["SEN1"],
        chunker_version="semantic:test",
        text=text,
    )
    entities = [
        Entity(
            entity_id=identifier,
            canonical_name=name,
            name_key=name.upper(),
            aliases=[],
            is_value=False,
            normalized_value=None,
            mention_ids=[],
            source_ids=["SRC1"],
        )
        for identifier, name in (("ENT1", "Aspirin"), ("ENT2", "fever"))
    ]
    evidence = Evidence(
        evidence_id="EVI1",
        source_id="SRC1",
        start=0,
        end=len(text),
        text=text,
        text_sha256="b" * 64,
        sentence_ids=["SEN1"],
    )
    claim = Claim(
        claim_id="CLA1",
        subject_entity_id="ENT1",
        object_entity_id="ENT2",
        predicate="reduces",
        predicates=["reduces"],
        predicate_key="reduce",
        evidence_ids=["EVI1"],
        raw_relation_keys=["REL1"],
        chunk_ids=["CHK1"],
        llm_quotes=[text],
        resolved_from=[],
    )
    owners = [
        ("ENT1", "entity_name"),
        ("ENT2", "entity_name"),
        ("ENT1", "entity_profile"),
        ("ENT2", "entity_profile"),
        ("CLA1", "triple_context"),
        ("CHK1", "chunk_text"),
    ]
    embeddings = [
        Embedding(
            embedding_id=f"EMB{i}",
            owner_id=owner,
            kind=kind,
            model="bge-test",
            revision="1",
            representation_version="test-v1",
            input_hash="c" * 64,
            text=f"{owner}:{kind}",
            dimension=3,
            truncated=False,
            status="GENERATED",
        )
        for i, (owner, kind) in enumerate(owners)
    ]
    artifact = Artifact(
        directory=Path("unused"),
        run_config={
            "encoder": {"model": "bge-test", "revision": "1", "dimension": 3},
            "config": {"llm": {"model": "qwen-test"}},
        },
        graph={},
        sources=[source],
        sentences=[],
        chunks=[chunk],
        mentions=[],
        raw_relations=[],
        evidence=[evidence],
        entities=entities,
        synonym_edges=[],
        claims=[claim],
        errors=[],
        resolution_events=[],
        synonym_events=[],
        embeddings=embeddings,
        embedding_rows=list(range(len(embeddings))),
        vectors=np.tile(np.asarray([[1.0, 0.0, 0.0]], dtype=np.float32), (len(embeddings), 1)),
    )
    parsed = ({"elements": [{"startOffset": 0, "endOffset": len(text), "pageNumbers": [2]}]},)

    package = project_research_artifact(manifest, "a" * 64, artifact, parsed)

    assert len(package.entities) == 2
    assert len(package.claims) == 1
    assert package.claims[0].predicate_key == "reduce"
    assert package.evidence[0].page == 2
    assert len(package.embeddings) == 1
    assert {item.kind for item in package.auxiliary_embeddings} == {
        "ENTITY_NAME",
        "ENTITY_PROFILE",
        "CHUNK_TEXT",
    }
