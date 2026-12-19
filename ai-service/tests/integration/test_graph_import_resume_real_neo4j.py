"""A partial bounded import remains hidden and can be resumed without duplicate nodes."""

import os
from typing import Any
from uuid import uuid4

import pytest
from neo4j import GraphDatabase

from scigraphrag.infrastructure.neo4j import graph_importer
from scigraphrag.infrastructure.neo4j.graph_importer import Neo4jGraphImporter
from scigraphrag.pipeline.graph.build import BuildGraphPackage, GraphEntity


@pytest.mark.integration
def test_resumes_after_committed_batch_without_duplicates(monkeypatch: Any) -> None:
    if os.environ.get("AI_GRAPH_INTEGRATION") != "1":
        pytest.skip("set AI_GRAPH_INTEGRATION=1 for real Neo4j graph integration")
    project_id, build_id = uuid4(), uuid4()
    entities = tuple(GraphEntity(uuid4(), f"Entity {index}", "CONCEPT", ()) for index in range(130))
    package = BuildGraphPackage(
        project_id,
        build_id,
        "a" * 64,
        "integration-v1",
        entities,
        (),
        (),
        (),
        {"embedding.provider": "test", "embedding.model": "test", "embedding.revision": "1"},
    )
    driver = GraphDatabase.driver(
        os.environ["AI_NEO4J_URI"],
        auth=(os.environ["AI_NEO4J_USERNAME"], os.environ["AI_NEO4J_PASSWORD"]),
    )
    database = os.environ.get("AI_NEO4J_DATABASE", "neo4j")
    importer = Neo4jGraphImporter(driver, database, embedding_dimensions=3)
    original_run = graph_importer._BatchedWriter.run

    def interrupt_after_first_batch(self: Any, query: str, **parameters: Any) -> Any:
        if "entities" in parameters and len(parameters["entities"]) > 64:
            original_run(
                self, query, **{**parameters, "entities": parameters["entities"][:64]}
            ).consume()
            raise RuntimeError("simulated interrupted import")
        return original_run(self, query, **parameters)

    try:
        importer.ensure_schema()
        with monkeypatch.context() as patch:
            patch.setattr(graph_importer._BatchedWriter, "run", interrupt_after_first_batch)
            with pytest.raises(RuntimeError, match="interrupted"):
                importer.import_package(package)
        with driver.session(database=database) as session:
            state = session.run(
                "MATCH (b:GraphBuild {projectId: $projectId, buildId: $buildId}) "
                "RETURN b.status AS status",
                projectId=str(project_id),
                buildId=str(build_id),
            ).single(strict=True)
            count = session.run(
                "MATCH (n:Entity {projectId: $projectId, buildId: $buildId}) "
                "RETURN count(n) AS count",
                projectId=str(project_id),
                buildId=str(build_id),
            ).single(strict=True)
        assert state["status"] == "IMPORTING"
        assert count["count"] == 64
        assert importer.import_package(package) is True
        assert importer.import_package(package) is False
        with driver.session(database=database) as session:
            count = session.run(
                "MATCH (n:Entity {projectId: $projectId, buildId: $buildId}) "
                "RETURN count(n) AS count",
                projectId=str(project_id),
                buildId=str(build_id),
            ).single(strict=True)
        assert count["count"] == 130
    finally:
        with driver.session(database=database) as session:
            session.run(
                "MATCH (n {projectId: $projectId, buildId: $buildId}) DETACH DELETE n",
                projectId=str(project_id),
                buildId=str(build_id),
            ).consume()
        driver.close()
