import os
from uuid import uuid4

import pytest
from neo4j import GraphDatabase

from scigraphrag.application.dto.graph_api import (
    AssertionSearchRequest,
    AssertionStatus,
    CurationActionType,
    CurationRequest,
    EvidenceRequest,
    GraphQueryRequest,
    GraphQueryType,
    HiddenPathOverviewRequest,
    HiddenPathRequest,
    TargetType,
)
from scigraphrag.application.ports.outbound.graph_repository import AcceptanceEmbedding
from scigraphrag.infrastructure.neo4j.graph_importer import Neo4jGraphImporter
from scigraphrag.infrastructure.neo4j.graph_repository import Neo4jGraphRepository
from scigraphrag.pipeline.graph.build import (
    BuildGraphPackage,
    GraphClaim,
    GraphEntity,
    GraphEntityMention,
    GraphEvidence,
    TripleEmbedding,
)
from scigraphrag.pipeline.retrieval.planning import CompiledPlan, CompiledStep, Direction


def _opt_in() -> None:
    if os.environ.get("AI_GRAPH_INTEGRATION") != "1":
        pytest.skip("set AI_GRAPH_INTEGRATION=1 for real Neo4j graph integration")


@pytest.mark.integration
def test_isolated_entity_keeps_direct_paper_mention_evidence() -> None:
    _opt_in()
    project_id, build_id = uuid4(), uuid4()
    entity = GraphEntity(uuid4(), "Standalone Method", "METHOD", ("SM",))
    legacy_entity = GraphEntity(uuid4(), "Legacy Method", "METHOD", ())
    mention_evidence = GraphEvidence(
        uuid4(),
        uuid4(),
        uuid4(),
        "chunk-mention",
        "Standalone Method",
        "a" * 64,
        4,
        "Methods",
        12,
        29,
    )
    legacy_evidence = GraphEvidence(
        uuid4(),
        uuid4(),
        uuid4(),
        "chunk-legacy",
        "The Legacy Method is evaluated in this section.",
        "b" * 64,
        7,
        "Evaluation",
        30,
        78,
    )
    package = BuildGraphPackage(
        project_id,
        build_id,
        "b" * 64,
        "integration-v1",
        (entity, legacy_entity),
        (legacy_evidence,),
        (),
        (),
        {
            "embedding.provider": "integration",
            "embedding.model": "bge-base-en-v1.5",
            "embedding.revision": "test",
        },
        entity_mentions=(GraphEntityMention(entity.entity_id, mention_evidence),),
    )
    driver = GraphDatabase.driver(
        os.environ["AI_NEO4J_URI"],
        auth=(os.environ["AI_NEO4J_USERNAME"], os.environ["AI_NEO4J_PASSWORD"]),
    )
    database = os.environ.get("AI_NEO4J_DATABASE", "neo4j")
    importer = Neo4jGraphImporter(driver, database, embedding_dimensions=768)
    repository = Neo4jGraphRepository(driver, database)
    try:
        importer.ensure_schema()
        repository.ensure_schema()
        assert importer.import_package(package) is True
        request_scope = {
            "correlationId": uuid4(),
            "projectId": project_id,
            "requestedByUserId": uuid4(),
            "requestedByMemberId": uuid4(),
            "buildId": build_id,
        }
        result = repository.query(
            GraphQueryRequest(
                **request_scope,
                queryType=GraphQueryType.SEARCH,
                text="Standalone Method",
                maxDepth=1,
                maxNodes=10,
            )
        )
        assert result["nodes"][0]["paperMentions"] == [str(mention_evidence.paper_id)]
        resolved = repository.evidence(
            EvidenceRequest(
                **request_scope,
                targetType=TargetType.ENTITY,
                targetId=entity.entity_id,
            )
        )
        assert resolved["target"] == {
            "id": str(entity.entity_id),
            "name": "Standalone Method",
            "type": "METHOD",
            "aliases": ["SM"],
        }
        assert [item["text"] for item in resolved["evidence"]] == ["Standalone Method"]
        legacy_result = repository.query(
            GraphQueryRequest(
                **request_scope,
                queryType=GraphQueryType.SEARCH,
                text="Legacy Method",
                maxDepth=1,
                maxNodes=10,
            )
        )
        assert legacy_result["nodes"][0]["paperMentions"] == [str(legacy_evidence.paper_id)]
        legacy_resolved = repository.evidence(
            EvidenceRequest(
                **request_scope,
                targetType=TargetType.ENTITY,
                targetId=legacy_entity.entity_id,
            )
        )
        assert legacy_resolved["target"]["name"] == "Legacy Method"
        assert [item["text"] for item in legacy_resolved["evidence"]] == [
            "The Legacy Method is evaluated in this section."
        ]
    finally:
        with driver.session(database=database) as session:
            session.run(
                "MATCH (n {projectId: $projectId, buildId: $buildId}) DETACH DELETE n",
                projectId=str(project_id),
                buildId=str(build_id),
            ).consume()
        driver.close()


@pytest.mark.integration
def test_build_import_query_path_curation_and_project_isolation() -> None:
    _opt_in()
    uri = os.environ["AI_NEO4J_URI"]
    username = os.environ["AI_NEO4J_USERNAME"]
    password = os.environ["AI_NEO4J_PASSWORD"]
    database = os.environ.get("AI_NEO4J_DATABASE", "neo4j")
    project_id, build_id = uuid4(), uuid4()
    entities = tuple(GraphEntity(uuid4(), name, "CONCEPT", ()) for name in ("A", "B", "C"))
    evidence = tuple(
        GraphEvidence(
            uuid4(),
            uuid4(),
            uuid4(),
            f"chunk-{index}",
            f"Evidence {index}",
            f"{index}" * 64,
            index,
            "Results",
            index * 10,
            index * 10 + 10,
        )
        for index in (1, 2, 3)
    )
    claims = (
        GraphClaim(
            uuid4(),
            entities[0].entity_id,
            entities[1].entity_id,
            "RELATES_TO",
            "POSITIVE",
            "ASSERTED",
            {},
            "",
            0.8,
            "ACCEPTED",
            True,
            True,
            evidence[0].evidence_id,
        ),
        GraphClaim(
            uuid4(),
            entities[1].entity_id,
            entities[2].entity_id,
            "RELATES_TO",
            "POSITIVE",
            "ASSERTED",
            {},
            "",
            0.7,
            "ACCEPTED",
            True,
            True,
            evidence[1].evidence_id,
        ),
        GraphClaim(
            uuid4(),
            entities[0].entity_id,
            entities[2].entity_id,
            "RELATES_TO",
            "POSITIVE",
            "ASSERTED",
            {},
            "",
            0.6,
            "NEEDS_REVIEW",
            True,
            False,
            evidence[2].evidence_id,
        ),
    )
    embeddings = tuple(
        TripleEmbedding(
            uuid4(), claim.claim_id, f"{index}" * 64, f"triple {index}", (1.0,) + (0.0,) * 767
        )
        for index, claim in enumerate(claims[:2], start=1)
    )
    package = BuildGraphPackage(
        project_id,
        build_id,
        "a" * 64,
        "integration-v1",
        entities,
        evidence,
        claims,
        embeddings,
        {
            "embedding.provider": "integration",
            "embedding.model": "bge-base-en-v1.5",
            "embedding.revision": "test",
        },
    )
    driver = GraphDatabase.driver(uri, auth=(username, password))
    importer = Neo4jGraphImporter(driver, database, embedding_dimensions=768)
    repository = Neo4jGraphRepository(driver, database)
    correlation_id, user_id, member_id = uuid4(), uuid4(), uuid4()
    try:
        importer.ensure_schema()
        repository.ensure_schema()
        assert importer.import_package(package) is True
        assert importer.import_package(package) is False

        result = repository.query(
            GraphQueryRequest(
                correlationId=correlation_id,
                projectId=project_id,
                requestedByUserId=user_id,
                requestedByMemberId=member_id,
                buildId=build_id,
                queryType=GraphQueryType.SEARCH,
                text="A",
                maxDepth=2,
                maxNodes=10,
            )
        )
        assert {item["id"] for item in result["nodes"]} == {
            str(entity.entity_id) for entity in entities
        }
        assert len(result["edges"]) == 3
        assert {item["status"] for item in result["edges"]} == {
            "ACCEPTED",
            "NEEDS_REVIEW",
        }
        mentions_by_entity = {item["id"]: item["paperMentions"] for item in result["nodes"]}
        assert mentions_by_entity == {
            str(entities[0].entity_id): sorted(
                (str(evidence[0].paper_id), str(evidence[2].paper_id))
            ),
            str(entities[1].entity_id): sorted(
                (str(evidence[0].paper_id), str(evidence[1].paper_id))
            ),
            str(entities[2].entity_id): sorted(
                (str(evidence[1].paper_id), str(evidence[2].paper_id))
            ),
        }

        browse_result = repository.query(
            GraphQueryRequest(
                correlationId=correlation_id,
                projectId=project_id,
                requestedByUserId=user_id,
                requestedByMemberId=member_id,
                buildId=build_id,
                queryType=GraphQueryType.SEARCH,
                text="",
                maxDepth=2,
                maxNodes=10,
            )
        )
        assert {item["id"] for item in browse_result["nodes"]} == {
            str(entity.entity_id) for entity in entities
        }
        assert len(browse_result["edges"]) == 3
        assert browse_result["truncated"] is False

        bounded_request = GraphQueryRequest(
            correlationId=correlation_id,
            projectId=project_id,
            requestedByUserId=user_id,
            requestedByMemberId=member_id,
            buildId=build_id,
            queryType=GraphQueryType.SEARCH,
            text="",
            maxDepth=2,
            maxNodes=2,
        )
        bounded_result = repository.query(bounded_request)
        bounded_replay = repository.query(bounded_request)
        expected_ids = [str(entities[0].entity_id), str(entities[1].entity_id)]
        assert [item["id"] for item in bounded_result["nodes"]] == expected_ids
        assert bounded_replay == bounded_result
        assert bounded_result["truncated"] is True
        assert [item["id"] for item in bounded_result["edges"]] == [str(claims[0].claim_id)]
        selected_ids = {item["id"] for item in bounded_result["nodes"]}
        assert all(
            edge["sourceId"] in selected_ids and edge["targetId"] in selected_ids
            for edge in bounded_result["edges"]
        )

        single_node_result = repository.query(bounded_request.model_copy(update={"maxNodes": 1}))
        assert [item["id"] for item in single_node_result["nodes"]] == [str(entities[0].entity_id)]
        assert single_node_result["edges"] == []
        assert single_node_result["truncated"] is True

        overview_request = bounded_request.model_copy(update={"maxDepth": 1, "offset": 0})
        first_page = repository.query(overview_request)
        second_page = repository.query(overview_request.model_copy(update={"offset": 2}))
        assert [node["id"] for node in first_page["nodes"]] == expected_ids
        assert [node["id"] for node in second_page["nodes"]] == [str(entities[2].entity_id)]
        assert first_page["truncated"] is True
        assert second_page["truncated"] is False
        assert {
            node["id"]: node["paperMentions"]
            for page in (first_page, second_page)
            for node in page["nodes"]
        } == mentions_by_entity
        assert {edge["id"] for page in (first_page, second_page) for edge in page["edges"]} == {
            str(claim.claim_id) for claim in claims
        }

        linear_plan = CompiledPlan(
            root_mention="A",
            root_variable="x0",
            target_variable="x2",
            steps=(
                CompiledStep(
                    "s1",
                    "x0",
                    "x1",
                    "A relates to B",
                    ("RELATES_TO",),
                    Direction.OUTGOING,
                    (),
                    "POSITIVE",
                    "ASSERTED",
                    (),
                ),
                CompiledStep(
                    "s2",
                    "x1",
                    "x2",
                    "B relates to C",
                    ("RELATES_TO",),
                    Direction.OUTGOING,
                    (),
                    "POSITIVE",
                    "ASSERTED",
                    (),
                ),
            ),
        )
        plan_result = repository.retrieve_linear_plan(
            project_id,
            build_id,
            linear_plan,
            embeddings[0].vector,
            (embeddings[0].vector, embeddings[1].vector),
            embedding_model="bge-base-en-v1.5",
            evidence_limit=10,
            candidate_budget=20,
        )
        assert plan_result.failure_code is None
        assert plan_result.root_entity_id == str(entities[0].entity_id)
        assert [item["claimId"] for item in plan_result.contexts] == [
            str(claim.claim_id) for claim in claims[:2]
        ]
        assert plan_result.contexts[0]["evidence"] == [
            {
                "id": str(evidence[0].evidence_id),
                "paperId": str(evidence[0].paper_id),
                "processingVersionId": str(evidence[0].processing_version_id),
                "sourceLocation": {
                    "page": evidence[0].page,
                    "section": evidence[0].section,
                    "startOffset": evidence[0].start_offset,
                    "endOffset": evidence[0].end_offset,
                },
                "text": evidence[0].text,
                "checksum": evidence[0].checksum,
            }
        ]

        duplicate_root_id = uuid4()
        with driver.session(database=database) as session:
            session.run(
                "CREATE (:Entity {projectId: $projectId, buildId: $buildId, "
                "entityId: $entityId, canonicalName: 'A', aliases: [], "
                "entityType: 'CONCEPT', active: true})",
                projectId=str(project_id),
                buildId=str(build_id),
                entityId=str(duplicate_root_id),
            ).consume()
        triple_first = repository.retrieve_linear_plan(
            project_id,
            build_id,
            linear_plan,
            embeddings[0].vector,
            (embeddings[0].vector, embeddings[1].vector),
            embedding_model="bge-base-en-v1.5",
            evidence_limit=10,
            candidate_budget=20,
            root_linking_method_id="research-v2-triple-first-v1",
            root_max_seeds=2,
        )
        assert triple_first.failure_code is None
        assert triple_first.root_candidate_count == 2
        assert triple_first.root_entity_id == str(entities[0].entity_id)

        # A claim can cite several passages. Path ranking must still emit one hop
        # for that claim, rather than duplicating it for each evidence node.
        with driver.session(database=database) as session:
            session.run(
                "MATCH (claim:Claim {projectId: $projectId, buildId: $buildId, "
                "claimId: $claimId}), "
                "(evidence:Evidence {projectId: $projectId, buildId: $buildId, "
                "evidenceId: $evidenceId}) "
                "MERGE (claim)-[:SUPPORTED_BY]->(evidence)",
                projectId=str(project_id),
                buildId=str(build_id),
                claimId=str(claims[0].claim_id),
                evidenceId=str(evidence[2].evidence_id),
            ).consume()

        paths = repository.hidden_paths(
            HiddenPathRequest(
                correlationId=correlation_id,
                resultId=uuid4(),
                idempotencyKey="integration-hidden-path",
                projectId=project_id,
                requestedByUserId=user_id,
                requestedByMemberId=member_id,
                buildId=build_id,
                sourceEntityId=entities[0].entity_id,
                targetEntityId=entities[2].entity_id,
                maxHops=2,
                maxPaths=10,
            ),
            embeddings[0].vector,
            "bge-base-en-v1.5",
            candidate_budget=20,
        )
        assert paths["outcome"] == "PATHS_FOUND"
        assert len(paths["paths"][0]["hops"]) == 2
        assert len(paths["paths"][0]["hops"][0]["evidence"]) == 2

        overview = repository.hidden_path_overview(
            HiddenPathOverviewRequest(
                correlationId=correlation_id,
                resultId=uuid4(),
                idempotencyKey="integration-hidden-overview",
                projectId=project_id,
                requestedByUserId=user_id,
                requestedByMemberId=member_id,
                buildId=build_id,
                maxHops=3,
                maxPaths=1,
            ),
            embeddings[0].vector,
            "bge-base-en-v1.5",
            candidate_budget=20,
        )
        assert overview["outcome"] == "PATHS_FOUND"
        assert len(overview["paths"]) == 1
        assert overview["paths"][0]["hops"]
        assert overview["paths"][0]["hops"][0]["evidence"]
        assert overview["paths"][0]["score"] == pytest.approx(paths["paths"][0]["score"])

        resolved = repository.evidence(
            EvidenceRequest(
                correlationId=correlation_id,
                projectId=project_id,
                requestedByUserId=user_id,
                requestedByMemberId=member_id,
                buildId=build_id,
                targetType=TargetType.ASSERTION,
                targetId=claims[0].claim_id,
            )
        )
        assert resolved["evidence"][0]["text"] == "Evidence 1"

        page = repository.search_assertions(
            AssertionSearchRequest(
                correlationId=correlation_id,
                projectId=project_id,
                requestedByUserId=user_id,
                requestedByMemberId=member_id,
                buildId=build_id,
                status=AssertionStatus.ACCEPTED,
                page=0,
                size=20,
            )
        )
        assert page["page"]["totalElements"] == 2
        assert set(page["items"][0]) == {
            "assertionId",
            "subjectEntityId",
            "predicate",
            "objectEntityId",
            "status",
            "valid",
            "active",
            "qualifiers",
            "evidence",
        }
        assert {item["assertionId"] for item in page["items"]} == {
            str(claim.claim_id) for claim in claims[:2]
        }
        assert {item["predicate"] for item in page["items"]} == {"RELATES_TO"}

        accept = CurationRequest(
            correlationId=correlation_id,
            actionId=uuid4(),
            idempotencyKey="integration-accept-claim",
            projectId=project_id,
            requestedByUserId=user_id,
            requestedByMemberId=member_id,
            buildId=build_id,
            actionType=CurationActionType.ACCEPT_EXISTING_ASSERTION,
            targetId=claims[2].claim_id,
            reason="Scientific validation completed",
        )
        acceptance = repository.acceptance_embedding_input(accept)
        assert acceptance.model == "bge-base-en-v1.5"
        accepted_vector = AcceptanceEmbedding(
            acceptance.text,
            embeddings[0].vector,
            acceptance.model,
        )
        assert repository.curate(accept, accepted_vector)["status"] == "APPLIED"
        replay = repository.acceptance_embedding_input(accept)
        assert replay.replay_status == "APPLIED"
        with driver.session(database=database) as session:
            accepted = session.run(
                "MATCH (embedding:TripleContextEmbedding {projectId: $projectId, "
                "buildId: $buildId, claimId: $claimId})-[:EMBEDS_CLAIM]->"
                "(claim:Claim {active: true, status: 'ACCEPTED'}) "
                "RETURN count(embedding) AS count",
                projectId=str(project_id),
                buildId=str(build_id),
                claimId=str(claims[2].claim_id),
            ).single(strict=True)
        assert accepted["count"] == 1

        action = CurationRequest(
            correlationId=correlation_id,
            actionId=uuid4(),
            idempotencyKey="integration-withdraw-claim",
            projectId=project_id,
            requestedByUserId=user_id,
            requestedByMemberId=member_id,
            buildId=build_id,
            actionType=CurationActionType.WITHDRAW_ACCEPTED_ASSERTION,
            targetId=claims[1].claim_id,
            reason="Integration cascade verification",
        )
        assert repository.curate(action)["status"] == "APPLIED"
        assert repository.curate(action)["status"] == "APPLIED"

        after = repository.hidden_paths(
            HiddenPathRequest(
                correlationId=correlation_id,
                resultId=uuid4(),
                idempotencyKey="integration-hidden-after",
                projectId=project_id,
                requestedByUserId=user_id,
                requestedByMemberId=member_id,
                buildId=build_id,
                sourceEntityId=entities[0].entity_id,
                targetEntityId=entities[2].entity_id,
                maxHops=2,
                maxPaths=10,
            ),
            embeddings[0].vector,
            "bge-base-en-v1.5",
            candidate_budget=20,
        )
        assert after["outcome"] == "NO_GROUNDED_PATH"

        delete_relation = CurationRequest(
            correlationId=correlation_id,
            actionId=uuid4(),
            idempotencyKey="integration-delete-relation",
            projectId=project_id,
            requestedByUserId=user_id,
            requestedByMemberId=member_id,
            buildId=build_id,
            actionType=CurationActionType.DELETE_EXISTING_RELATION,
            targetId=claims[0].claim_id,
            reason="Relation invalidated by curator",
        )
        assert repository.curate(delete_relation)["status"] == "APPLIED"
        deleted_relation_evidence = repository.evidence(
            EvidenceRequest(
                correlationId=correlation_id,
                projectId=project_id,
                requestedByUserId=user_id,
                requestedByMemberId=member_id,
                buildId=build_id,
                targetType=TargetType.RELATION,
                targetId=claims[0].claim_id,
            )
        )
        assert deleted_relation_evidence["assertions"] == []
        assert deleted_relation_evidence["evidence"] == []
        accepted_after_delete = repository.search_assertions(
            AssertionSearchRequest(
                correlationId=correlation_id,
                projectId=project_id,
                requestedByUserId=user_id,
                requestedByMemberId=member_id,
                buildId=build_id,
                status=AssertionStatus.ACCEPTED,
                page=0,
                size=20,
            )
        )
        assert str(claims[0].claim_id) not in {
            item["assertionId"] for item in accepted_after_delete["items"]
        }

        merge = CurationRequest(
            correlationId=correlation_id,
            actionId=uuid4(),
            idempotencyKey="integration-merge-entities",
            projectId=project_id,
            requestedByUserId=user_id,
            requestedByMemberId=member_id,
            buildId=build_id,
            actionType=CurationActionType.MERGE_EXISTING_ENTITIES,
            targetId=entities[0].entity_id,
            mergeTargetEntityId=entities[2].entity_id,
            reason="Duplicate entity confirmed",
        )
        assert repository.curate(merge)["status"] == "APPLIED"

        delete_entity = CurationRequest(
            correlationId=correlation_id,
            actionId=uuid4(),
            idempotencyKey="integration-delete-entity",
            projectId=project_id,
            requestedByUserId=user_id,
            requestedByMemberId=member_id,
            buildId=build_id,
            actionType=CurationActionType.DELETE_EXISTING_ENTITY,
            targetId=entities[1].entity_id,
            reason="Entity removed from trusted graph",
        )
        assert repository.curate(delete_entity)["status"] == "APPLIED"
        with driver.session(database=database) as session:
            effect_count = session.run(
                "MATCH (effect:CurationEffect {projectId: $projectId, buildId: $buildId}) "
                "RETURN count(effect) AS count",
                projectId=str(project_id),
                buildId=str(build_id),
            ).single(strict=True)["count"]
        assert effect_count == 5
    finally:
        with driver.session(database=database) as session:
            session.run(
                "MATCH (node {projectId: $projectId}) DETACH DELETE node",
                projectId=str(project_id),
            ).consume()
        driver.close()
