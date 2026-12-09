"""Exercise the versioned SciGraph build package against a disposable real Neo4j."""

import os
from typing import Any
from uuid import uuid4

import pytest
from neo4j import GraphDatabase
from tests.unit.test_graph_build_pipeline import FakeEmbeddings, _manifest, _two_chunk_artifact
from tests.unit.test_scigraph_v2_build import _SciGraphLlm

from scigraphrag.infrastructure.neo4j.graph_importer import Neo4jGraphImporter
from scigraphrag.infrastructure.neo4j.graph_repository import Neo4jGraphRepository
from scigraphrag.pipeline.graph.build import GraphExtractor
from scigraphrag.pipeline.retrieval.planning import CompiledPlan, CompiledStep, Direction


@pytest.mark.integration
def test_scigraph_v2_imports_four_vector_families_with_build_scope() -> None:
    if os.environ.get("AI_GRAPH_INTEGRATION") != "1":
        pytest.skip("set AI_GRAPH_INTEGRATION=1 for real Neo4j graph integration")
    manifest = _manifest().model_copy(
        update={"projectId": uuid4(), "buildId": uuid4(), "pipelineConfigId": "scigraph-v2-test"}
    )
    # Keep the artifact lineage bound to the newly selected Project.
    artifact = _two_chunk_artifact()
    artifact["lineage"]["projectId"] = str(manifest.projectId)
    from tests.unit.test_graph_build_pipeline import _rehash_artifact

    _rehash_artifact(artifact)
    package = GraphExtractor(_SciGraphLlm(), FakeEmbeddings(), llm_max_output_tokens=1024).build(
        manifest, "a" * 64, (artifact,)
    )
    driver = GraphDatabase.driver(
        os.environ["AI_NEO4J_URI"],
        auth=(os.environ["AI_NEO4J_USERNAME"], os.environ["AI_NEO4J_PASSWORD"]),
    )
    database = os.environ.get("AI_NEO4J_DATABASE", "neo4j")
    importer = Neo4jGraphImporter(driver, database, embedding_dimensions=3)
    try:
        importer.ensure_schema()
        with driver.session(database=database) as session:
            indexes = session.run("SHOW INDEXES YIELD name, type RETURN name, type")
            assert {row["name"] for row in indexes if row["type"] == "VECTOR"} >= {
                "triple_context_embedding",
                "graph_aux_embedding",
            }
        assert importer.import_package(package) is True
        assert importer.import_package(package) is False
        repository = Neo4jGraphRepository(driver, database)
        assert (
            repository.pipeline_config_id(manifest.projectId, manifest.buildId)
            == "scigraph-v2-test"
        )
        with driver.session(database=database) as session:
            records = session.run(
                "MATCH (embedding:GraphAuxEmbedding {projectId: $projectId, buildId: $buildId}) "
                "RETURN embedding.kind AS kind, count(*) AS total",
                projectId=str(manifest.projectId),
                buildId=str(manifest.buildId),
            )
            kinds: dict[str, Any] = {row["kind"]: row["total"] for row in records}
            claims = session.run(
                "MATCH (claim:Claim {projectId: $projectId, buildId: $buildId}) "
                "RETURN claim.predicateKey AS predicateKey, claim.evidenceCount AS evidenceCount",
                projectId=str(manifest.projectId),
                buildId=str(manifest.buildId),
            ).single(strict=True)
        assert kinds == {"ENTITY_NAME": 2, "ENTITY_PROFILE": 2, "CHUNK_TEXT": 2}
        assert dict(claims) == {"predicateKey": "reduces", "evidenceCount": 2}
        assert repository.match_scigraph_predicates(
            manifest.projectId,
            manifest.buildId,
            "reduces",
            (1.0, 0.0, 0.0),
            "bge-test",
            5,
        ) == ("reduces",)
        plan = CompiledPlan(
            "Aspirin",
            "x0",
            "x1",
            (
                CompiledStep(
                    "s1",
                    "x0",
                    "x1",
                    "Aspirin reduces fever",
                    ("reduces",),
                    Direction.ANY,
                    (),
                    None,
                    None,
                    (),
                ),
            ),
        )
        retrieval = repository.retrieve_linear_plan(
            manifest.projectId,
            manifest.buildId,
            plan,
            (1.0, 0.0, 0.0),
            ((1.0, 0.0, 0.0),),
            embedding_model="bge-test",
            evidence_limit=10,
            candidate_budget=20,
            root_linking_method_id="research-v2-triple-first-v1",
            root_max_seeds=2,
            question_vector=(1.0, 0.0, 0.0),
        )
        assert retrieval.contexts
        fuzzy = repository.retrieve_linear_plan(
            manifest.projectId,
            manifest.buildId,
            CompiledPlan("Aspirine", "x0", "x1", plan.steps),
            (1.0, 0.0, 0.0),
            ((1.0, 0.0, 0.0),),
            embedding_model="bge-test",
            evidence_limit=10,
            candidate_budget=20,
            root_linking_method_id="research-v2-triple-first-v1",
            root_max_seeds=2,
            question_vector=(1.0, 0.0, 0.0),
        )
        assert fuzzy.contexts
        recovery = repository.recover_scigraph_claims(
            manifest.projectId, manifest.buildId, (1.0, 0.0, 0.0), "bge-test", 10
        )
        assert recovery and recovery[0]["claimId"] == str(package.claims[0].claim_id)
    finally:
        with driver.session(database=database) as session:
            session.run(
                "MATCH (node {projectId: $projectId}) DETACH DELETE node",
                projectId=str(manifest.projectId),
            ).consume()
        driver.close()
