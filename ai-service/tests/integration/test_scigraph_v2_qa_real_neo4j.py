"""Q2-Q8 acceptance of three branch plan types against disposable Neo4j."""

import os
from hashlib import sha256
from typing import Any, cast
from uuid import UUID, uuid4

import pytest
from neo4j import GraphDatabase
from tests.unit.test_graph_research import _qa
from tests.unit.test_scigraph_v2_query import _Llm, _plan

from scigraphrag.application.ports.outbound.model_provider import EmbeddingResult
from scigraphrag.application.use_cases.graph_research import GraphResearch
from scigraphrag.infrastructure.neo4j.graph_importer import Neo4jGraphImporter
from scigraphrag.infrastructure.neo4j.graph_repository import Neo4jGraphRepository
from scigraphrag.pipeline.graph.build import (
    BuildGraphPackage,
    GraphAuxEmbedding,
    GraphClaim,
    GraphEntity,
    GraphEvidence,
    TripleEmbedding,
)


class _SemanticEmbeddings:
    def embed(self, texts: tuple[str, ...]) -> EmbeddingResult:
        def vector(text: str) -> tuple[float, ...]:
            if "directed" in text:
                return (0.0, 1.0, 0.0)
            if "released" in text:
                return (1.0, 0.0, 0.0)
            return (0.0, 0.0, 1.0)

        return EmbeddingResult(
            vectors=tuple(vector(text) for text in texts),
            response_model="bge-test",
            dimensions=3,
        )


def _package(project_id: UUID, build_id: UUID) -> BuildGraphPackage:
    names = ("Film A", "Film B", "2009", "2013", "Director X")
    entity_ids = {name: uuid4() for name in names}
    entities = tuple(GraphEntity(entity_ids[name], name, "", ()) for name in names)
    relations = (
        ("Film A", "released", "2009", (1.0, 0.0, 0.0)),
        ("Film B", "released", "2013", (1.0, 0.0, 0.0)),
        ("Film A", "directed", "Director X", (0.0, 1.0, 0.0)),
        ("Film B", "directed", "Director X", (0.0, 1.0, 0.0)),
    )
    evidence: list[GraphEvidence] = []
    claims: list[GraphClaim] = []
    triples: list[TripleEmbedding] = []
    auxiliary: list[GraphAuxEmbedding] = []
    for name in names:
        for kind in ("ENTITY_NAME", "ENTITY_PROFILE"):
            text = name if kind == "ENTITY_NAME" else f"[ENTITY_PROFILE v3]\nname: {name}"
            auxiliary.append(
                GraphAuxEmbedding(
                    uuid4(),
                    str(entity_ids[name]),
                    kind,
                    "entity-name-v1" if kind == "ENTITY_NAME" else "entity-profile-v3",
                    sha256(text.encode()).hexdigest(),
                    text,
                    (0.0, 0.0, 1.0),
                )
            )
    for index, (subject, predicate, target, vector) in enumerate(relations):
        claim_id, evidence_id = uuid4(), uuid4()
        chunk_id = f"chunk-{index}"
        text = f"{subject} {predicate} {target}."
        evidence.append(
            GraphEvidence(
                evidence_id,
                uuid4(),
                uuid4(),
                chunk_id,
                text,
                sha256(text.encode()).hexdigest(),
                1,
                "Results",
                index * 100,
                index * 100 + len(text),
            )
        )
        claims.append(
            GraphClaim(
                claim_id,
                entity_ids[subject],
                entity_ids[target],
                predicate,
                "",
                "",
                {},
                "",
                1.0,
                "ACCEPTED",
                True,
                True,
                evidence_id,
                (evidence_id,),
                predicate,
            )
        )
        triples.append(
            TripleEmbedding(
                uuid4(),
                claim_id,
                sha256(text.encode()).hexdigest(),
                text,
                vector,
            )
        )
        auxiliary.append(
            GraphAuxEmbedding(
                uuid4(),
                chunk_id,
                "CHUNK_TEXT",
                "chunk-text-v1-truncate",
                sha256(text.encode()).hexdigest(),
                text,
                (0.0, 0.0, 1.0),
            )
        )
    return BuildGraphPackage(
        project_id,
        build_id,
        "a" * 64,
        "scigraph-v2-integration",
        entities,
        tuple(evidence),
        tuple(claims),
        tuple(triples),
        {"embedding.provider": "test", "embedding.model": "bge-test", "embedding.revision": "1"},
        auxiliary_embeddings=tuple(auxiliary),
    )


@pytest.mark.integration
@pytest.mark.parametrize(
    ("plan_type", "question", "relation", "expected"),
    [
        ("VERIFY", "Was Film A directed by Director X?", "directed", "yes"),
        (
            "PARALLEL_COMPARE",
            "Which was released earlier, Film A or Film B?",
            "released",
            "Film A",
        ),
        ("CONVERGING", "Who directed Film A and Film B?", "directed", "Director X"),
    ],
)
def test_scigraph_branch_plan_against_real_neo4j(
    plan_type: str, question: str, relation: str, expected: str
) -> None:
    if os.environ.get("AI_GRAPH_INTEGRATION") != "1":
        pytest.skip("set AI_GRAPH_INTEGRATION=1 for real Neo4j graph integration")
    project_id, build_id = uuid4(), uuid4()
    package = _package(project_id, build_id)
    driver = GraphDatabase.driver(
        os.environ["AI_NEO4J_URI"],
        auth=(os.environ["AI_NEO4J_USERNAME"], os.environ["AI_NEO4J_PASSWORD"]),
    )
    database = os.environ.get("AI_NEO4J_DATABASE", "neo4j")
    try:
        importer = Neo4jGraphImporter(driver, database, embedding_dimensions=3)
        importer.ensure_schema()
        importer.import_package(package)
        plan = _plan(plan_type)
        if plan_type == "VERIFY":
            cast(list[dict[str, Any]], plan["steps"])[0]["source_entity_mention"] = "Film A"
        for step in cast(list[dict[str, Any]], plan["steps"]):
            step["relation_text"] = relation
            step["semantic_search_text"] = (
                f"{step['source_entity_mention']} {relation} {step['target_variable']}"
            )
        if plan_type == "VERIFY":
            plan["expected_entity_mention"] = "Director X"
        llm = _Llm(plan)
        service = GraphResearch(
            Neo4jGraphRepository(driver, database),
            _SemanticEmbeddings(),
            cast(Any, llm),
            max_hops=4,
            max_paths=20,
            traversal_method_id="scigraph-v2-test",
            traversal_candidate_budget=50,
            llm_max_output_tokens=1000,
        )
        request = _qa().model_copy(
            update={"projectId": project_id, "buildId": build_id, "question": question}
        )

        result = service.qa(request)

        assert result["outcome"] == "ANSWERED"
        assert result["answer"] == expected
        assert result["retrievalSummary"]["planType"] == plan_type
        assert result["citations"]
        assert result["evidencePaths"]
    finally:
        with driver.session(database=database) as session:
            session.run(
                "MATCH (node {projectId: $projectId}) DETACH DELETE node",
                projectId=str(project_id),
            ).consume()
        driver.close()
