"""Parameterized Neo4j adapter for Project/build-scoped graph research."""

import json
from hashlib import sha256
from typing import Any
from uuid import NAMESPACE_URL, UUID, uuid5

from neo4j import Driver, GraphDatabase, ManagedTransaction

from scigraphrag.application.dto.graph_api import (
    AssertionSearchRequest,
    CurationActionType,
    CurationRequest,
    EvidenceRequest,
    FindingValidityRequest,
    GraphQueryRequest,
    GraphQueryType,
    HiddenPathOverviewRequest,
    HiddenPathRequest,
    JsonObject,
)
from scigraphrag.application.ports.outbound.graph_repository import (
    AcceptanceEmbedding,
    AcceptanceEmbeddingInput,
    GraphConflictError,
    GraphPathCandidate,
    GraphRepository,
    GraphScopeNotFoundError,
    GraphValidationError,
    PlanRetrievalResult,
)
from scigraphrag.pipeline.retrieval.planning import CompiledPlan, CompiledStep, Direction


class Neo4jGraphRepository(GraphRepository):
    def __init__(self, driver: Driver, database: str = "neo4j") -> None:
        self._driver = driver
        self._database = database

    @classmethod
    def connect(
        cls, uri: str, username: str, password: str, database: str
    ) -> "Neo4jGraphRepository":
        return cls(GraphDatabase.driver(uri, auth=(username, password)), database)

    def close(self) -> None:
        self._driver.close()

    def ensure_schema(self) -> None:
        statements = (
            "CREATE CONSTRAINT graph_build_scope IF NOT EXISTS FOR (n:GraphBuild) "
            "REQUIRE (n.projectId, n.buildId) IS UNIQUE",
            "CREATE CONSTRAINT entity_scope IF NOT EXISTS FOR (n:Entity) "
            "REQUIRE (n.projectId, n.buildId, n.entityId) IS UNIQUE",
            "CREATE CONSTRAINT claim_scope IF NOT EXISTS FOR (n:Claim) "
            "REQUIRE (n.projectId, n.buildId, n.claimId) IS UNIQUE",
            "CREATE CONSTRAINT evidence_scope IF NOT EXISTS FOR (n:Evidence) "
            "REQUIRE (n.projectId, n.buildId, n.evidenceId) IS UNIQUE",
            "CREATE CONSTRAINT curation_effect_action IF NOT EXISTS "
            "FOR (n:CurationEffect) REQUIRE n.actionId IS UNIQUE",
            "CREATE INDEX claim_eligibility IF NOT EXISTS FOR (n:Claim) "
            "ON (n.projectId, n.buildId, n.status, n.valid, n.active)",
        )
        with self._driver.session(database=self._database) as session:
            for statement in statements:
                session.run(statement).consume()

    def query(self, request: GraphQueryRequest) -> JsonObject:
        self._assert_scope(request.projectId, request.buildId)
        params: dict[str, Any] = self._scope(request.projectId, request.buildId)
        probe_limit = request.maxNodes + 1
        params.update(
            {
                "text": (request.text or "").strip().casefold(),
                "entityIds": [str(value) for value in request.entityIds],
                "entityTypes": list(request.entityTypes),
                "relationTypes": list(request.relationTypes),
                "probeLimit": probe_limit,
                "offset": request.offset,
            }
        )
        overview = (
            request.queryType is GraphQueryType.SEARCH
            and not (request.text or "").strip()
            and not request.entityIds
            and not request.entityTypes
            and not request.relationTypes
            and request.maxDepth == 1
        )
        if request.queryType is GraphQueryType.SEARCH:
            seed = (
                "toLower(e.canonicalName) CONTAINS $text OR "
                "any(a IN coalesce(e.aliases, []) WHERE toLower(a) CONTAINS $text)"
            )
        else:
            seed = "e.entityId IN $entityIds"
        depth = request.maxDepth
        expansion = (
            "WITH e AS node, seedRank, 0 AS hopDepth"
            if overview
            else f"""
            WITH e AS seed, seedRank
            OPTIONAL MATCH path=(seed)-[links:CLAIM_LINK*0..{depth}]-(neighbor:Entity)
            WHERE all(link IN links WHERE link.projectId = $projectId AND link.buildId = $buildId
                      AND link.status = 'ACCEPTED' AND link.valid = true AND link.active = true
                      AND (size($relationTypes) = 0 OR link.predicate IN $relationTypes))
            WITH neighbor AS node, min(seedRank) AS seedRank, min(length(path)) AS hopDepth
            ORDER BY seedRank, hopDepth, toLower(node.canonicalName), node.entityId
            LIMIT $probeLimit
            """
        )
        paper_mentions = """
            OPTIONAL MATCH (node)-[:SUBJECT_OF|OBJECT_OF]->(claim:Claim)
                           -[:SUPPORTED_BY]->(evidence:Evidence)
            WHERE claim.projectId = $projectId AND claim.buildId = $buildId
              AND claim.valid = true
              AND ((claim.status = 'ACCEPTED' AND claim.active = true)
                   OR claim.status = 'NEEDS_REVIEW')
              AND evidence.projectId = $projectId AND evidence.buildId = $buildId
            WITH node, seedRank, hopDepth,
                 [paperId IN collect(DISTINCT evidence.paperId)
                  WHERE paperId IS NOT NULL] AS claimPapers
            OPTIONAL MATCH (node)-[:MENTIONED_IN]->(mention:Evidence)
            WHERE mention.projectId = $projectId AND mention.buildId = $buildId
            WITH node, seedRank, hopDepth, claimPapers,
                 collect(DISTINCT mention.paperId) AS mentionPapers
            OPTIONAL MATCH (inferred:Evidence {projectId: $projectId, buildId: $buildId})
            WHERE size(claimPapers) + size(mentionPapers) = 0
              AND ((size(trim(node.canonicalName)) >= 4 AND
                    toLower(inferred.text) CONTAINS toLower(node.canonicalName))
                   OR any(alias IN coalesce(node.aliases, []) WHERE size(trim(alias)) >= 4 AND
                          toLower(inferred.text) CONTAINS toLower(alias)))
            WITH node, seedRank, hopDepth, claimPapers, mentionPapers,
                 collect(DISTINCT inferred.paperId) AS inferredPapers
            WITH node, seedRank, hopDepth,
                 reduce(papers = claimPapers,
                         paperId IN CASE WHEN size(claimPapers) + size(mentionPapers) > 0
                                         THEN mentionPapers ELSE inferredPapers END |
                    CASE WHEN paperId IS NULL OR paperId IN papers
                         THEN papers ELSE papers + paperId END) AS paperMentions
            """
        node_cypher = f"""
            MATCH (e:Entity {{projectId: $projectId, buildId: $buildId}})
            WHERE coalesce(e.active, true) AND ({seed})
              AND (size($entityTypes) = 0 OR e.entityType IN $entityTypes)
            WITH DISTINCT e,
                 CASE
                   WHEN $text <> '' AND toLower(e.canonicalName) = $text THEN 0
                   WHEN $text <> '' AND any(alias IN coalesce(e.aliases, [])
                        WHERE toLower(alias) = $text) THEN 1
                   ELSE 2
                 END AS seedRank
            ORDER BY seedRank, toLower(e.canonicalName), e.entityId
            SKIP $offset LIMIT $probeLimit
            {expansion}
            {paper_mentions}
            RETURN node{{.entityId, .buildId, .entityType, .canonicalName,
                   .aliases, .status, paperMentions: paperMentions}} AS node
            ORDER BY seedRank, hopDepth, toLower(node.canonicalName), node.entityId
        """
        with self._driver.session(database=self._database) as session:
            candidate_nodes = [
                _node(dict(record["node"]))
                for record in session.run(node_cypher, **params)
                if record["node"]
            ]
            nodes = candidate_nodes[: request.maxNodes]
            node_ids = [str(node["id"]) for node in nodes]
            edge_cypher = """
                MATCH (claim:Claim {projectId: $projectId, buildId: $buildId}),
                      (source:Entity {projectId: $projectId, buildId: $buildId,
                       entityId: claim.subjectEntityId}),
                      (target:Entity {projectId: $projectId, buildId: $buildId,
                       entityId: claim.objectEntityId})
                WHERE (($includeCrossPage AND source.entityId IN $nodeIds)
                       OR (source.entityId IN $nodeIds AND target.entityId IN $nodeIds))
                  AND coalesce(source.active, true) AND coalesce(target.active, true)
                  AND claim.valid = true
                  AND ((claim.status = 'ACCEPTED' AND claim.active = true)
                       OR claim.status = 'NEEDS_REVIEW')
                  AND (size($relationTypes) = 0 OR claim.predicate IN $relationTypes)
                RETURN DISTINCT claim{.claimId, .buildId,
                       sourceEntityId: claim.subjectEntityId,
                       targetEntityId: claim.objectEntityId,
                       .predicate, .status, .valid, .active, .quality,
                       .evidenceCount} AS edge
                ORDER BY edge.claimId
            """
            edges = [
                _edge(dict(record["edge"]))
                for record in session.run(
                    edge_cypher,
                    **self._scope(request.projectId, request.buildId),
                    nodeIds=node_ids,
                    includeCrossPage=overview,
                    relationTypes=list(request.relationTypes),
                )
                if record["edge"]
            ]
        return {
            "buildId": str(request.buildId),
            "nodes": nodes,
            "edges": edges,
            "truncated": len(candidate_nodes) > request.maxNodes,
        }

    def evidence(self, request: EvidenceRequest) -> JsonObject:
        self._assert_scope(request.projectId, request.buildId)
        target_property = {
            "ENTITY": "entityId",
            "ASSERTION": "claimId",
            "RELATION": "claimId",
            "EVIDENCE_UNIT": "evidenceId",
        }[request.targetType.value]
        target_label = {
            "ENTITY": "Entity",
            "ASSERTION": "Claim",
            "RELATION": "Claim",
            "EVIDENCE_UNIT": "Evidence",
        }[request.targetType.value]
        cypher = f"""
            MATCH (target:{target_label} {{projectId: $projectId, buildId: $buildId,
                  {target_property}: $targetId}})
            OPTIONAL MATCH (claim:Claim {{projectId: $projectId, buildId: $buildId}})
            WHERE (target = claim OR (target:Entity AND
                   (claim.subjectEntityId = target.entityId
                    OR claim.objectEntityId = target.entityId))
                   OR (target:Evidence AND (claim)-[:SUPPORTED_BY]->(target)))
              AND claim.valid = true
              AND ((claim.status = 'ACCEPTED' AND claim.active = true)
                   OR claim.status = 'NEEDS_REVIEW')
            OPTIONAL MATCH (claim)-[:SUPPORTED_BY]->(evidence:Evidence)
            OPTIONAL MATCH (target)-[:MENTIONED_IN]->(mention:Evidence)
            OPTIONAL MATCH (inferred:Evidence {{projectId: $projectId, buildId: $buildId}})
            WHERE target:Entity AND
                  ((size(trim(target.canonicalName)) >= 4 AND
                    toLower(inferred.text) CONTAINS toLower(target.canonicalName))
                   OR any(alias IN coalesce(target.aliases, []) WHERE size(trim(alias)) >= 4 AND
                          toLower(inferred.text) CONTAINS toLower(alias)))
            RETURN target{{.*}} AS target,
                   collect(DISTINCT claim{{.*}}) AS claims,
                   collect(DISTINCT evidence{{.*}}) AS claimEvidence,
                   collect(DISTINCT mention{{.*}}) AS mentionEvidence,
                   collect(DISTINCT inferred{{.*}}) AS inferredEvidence
        """
        with self._driver.session(database=self._database) as session:
            record = session.run(
                cypher,
                **self._scope(request.projectId, request.buildId),
                targetId=str(request.targetId),
            ).single()
        if record is None:
            raise GraphScopeNotFoundError("graph target does not exist in requested scope")
        raw_target = dict(record["target"])
        target = (
            {
                "id": str(raw_target["entityId"]),
                "name": str(raw_target["canonicalName"]),
                "type": str(raw_target["entityType"]),
                "aliases": list(raw_target.get("aliases", [])),
            }
            if request.targetType.value == "ENTITY"
            else {
                "id": str(raw_target.get("claimId", request.targetId)),
                "name": str(raw_target.get("predicate", request.targetType.value)),
                "type": request.targetType.value,
            }
        )
        primary = [
            item for field in ("claimEvidence", "mentionEvidence") for item in record[field] if item
        ]
        raw_evidence = primary if primary else [item for item in record["inferredEvidence"] if item]
        by_id: dict[str, JsonObject] = {}
        for item in raw_evidence:
            resolved = _evidence(item)
            by_id[str(resolved["id"])] = resolved
        evidence = sorted(by_id.values(), key=lambda item: str(item["id"]))
        assertions = [_assertion(item, by_id) for item in record["claims"] if item]
        return {
            "buildId": str(request.buildId),
            "targetType": request.targetType.value,
            "targetId": str(request.targetId),
            "target": target,
            "evidence": evidence,
            "assertions": assertions,
        }

    def retrieve_for_qa(
        self, project_id: UUID, build_id: UUID, query_vector: tuple[float, ...], limit: int
    ) -> tuple[JsonObject, ...]:
        self._assert_scope(project_id, build_id)
        cypher = """
            MATCH (embedding:TripleContextEmbedding {projectId: $projectId,
                  buildId: $buildId, stale: false})
            WHERE embedding.dimension = size($vector)
            WITH embedding, vector.similarity.cosine(embedding.vector, $vector) AS score
            ORDER BY score DESC LIMIT $overfetch
            MATCH (embedding)-[:EMBEDS_CLAIM]->(claim:Claim)-[:SUPPORTED_BY]->(evidence:Evidence)
            WHERE embedding.representation = 'TRIPLE_CONTEXT'
              AND claim.projectId = $projectId
              AND claim.buildId = $buildId AND claim.status = 'ACCEPTED'
              AND claim.valid = true AND claim.active = true
            WITH claim, score, collect(DISTINCT evidence{.*}) AS evidence
            RETURN claim{.*, score: score, evidence: evidence} AS context
            ORDER BY score DESC, claim.claimId LIMIT $limit
        """
        with self._driver.session(database=self._database) as session:
            records = session.run(
                cypher,
                **self._scope(project_id, build_id),
                vector=list(query_vector),
                overfetch=max(limit * 3, limit),
                limit=limit,
            )
            return tuple(dict(record["context"]) for record in records)

    def pipeline_config_id(self, project_id: UUID, build_id: UUID) -> str:
        self._assert_scope(project_id, build_id)
        with self._driver.session(database=self._database) as session:
            record = session.run(
                "MATCH (build:GraphBuild {projectId: $projectId, buildId: $buildId}) "
                "RETURN build.pipelineConfigId AS configId",
                **self._scope(project_id, build_id),
            ).single(strict=True)
        return str(record["configId"])

    def recover_scigraph_claims(
        self,
        project_id: UUID,
        build_id: UUID,
        query_vector: tuple[float, ...],
        embedding_model: str,
        limit: int,
    ) -> tuple[JsonObject, ...]:
        self._assert_scope(project_id, build_id)
        compatibility = self._embedding_compatibility(project_id, build_id)
        if compatibility != (embedding_model, len(query_vector)):
            raise GraphValidationError("Q8b query/document embedding compatibility failed")
        with self._driver.session(database=self._database) as session:
            records = session.run(
                """
                MATCH (claim:Claim {projectId: $projectId, buildId: $buildId,
                      status: 'ACCEPTED', valid: true, active: true})
                MATCH (triple:TripleContextEmbedding {projectId: $projectId,
                      buildId: $buildId, stale: false, model: $model})-[:EMBEDS_CLAIM]->(claim)
                OPTIONAL MATCH (profile:GraphAuxEmbedding {projectId: $projectId,
                      buildId: $buildId, kind: 'ENTITY_PROFILE', stale: false, model: $model})
                WHERE profile.ownerId IN [claim.subjectEntityId, claim.objectEntityId]
                  AND profile.dimension = $dimension
                WITH claim, triple, max(
                    vector.similarity.cosine(profile.vector, $vector)
                ) AS profileScore
                WITH claim, (vector.similarity.cosine(triple.vector, $vector) + 1.0) / 2.0
                    AS tripleScore, coalesce((profileScore + 1.0) / 2.0, 0.0) AS profileScore
                RETURN claim.claimId AS claimId,
                       0.7 * tripleScore + 0.3 * profileScore AS score
                ORDER BY score DESC, claimId ASC
                LIMIT $limit
                """,
                **self._scope(project_id, build_id),
                model=embedding_model,
                dimension=len(query_vector),
                vector=list(query_vector),
                limit=limit,
            )
            claim_ids = [str(record["claimId"]) for record in records]
        return self._claim_contexts(project_id, build_id, claim_ids)

    def match_scigraph_predicates(
        self,
        project_id: UUID,
        build_id: UUID,
        relation_text: str,
        query_vector: tuple[float, ...],
        embedding_model: str,
        limit: int,
    ) -> tuple[str, ...]:
        self._assert_scope(project_id, build_id)
        if self._embedding_compatibility(project_id, build_id) != (
            embedding_model,
            len(query_vector),
        ):
            raise GraphValidationError("SciGraph Q5 embedding compatibility preflight failed")
        with self._driver.session(database=self._database) as session:
            records = list(
                session.run(
                    """
                MATCH (embedding:TripleContextEmbedding {projectId: $projectId,
                      buildId: $buildId, stale: false, model: $model})
                      -[:EMBEDS_CLAIM]->(claim:Claim {projectId: $projectId,
                      buildId: $buildId, status: 'ACCEPTED', valid: true, active: true})
                WITH claim.predicate AS predicate,
                     max(vector.similarity.cosine(embedding.vector, $vector)) AS cosine
                RETURN predicate, cosine
                ORDER BY cosine DESC, predicate ASC
                LIMIT $limit
                """,
                    **self._scope(project_id, build_id),
                    model=embedding_model,
                    vector=list(query_vector),
                    limit=limit,
                )
            )
        exact = [
            str(row["predicate"])
            for row in records
            if str(row["predicate"]).casefold() == relation_text.casefold()
        ]
        semantic = [str(row["predicate"]) for row in records if float(row["cosine"]) >= 0.10]
        return tuple(dict.fromkeys((*exact, *semantic)))

    def predicate_registry(self, project_id: UUID, build_id: UUID) -> frozenset[str]:
        self._assert_scope(project_id, build_id)
        with self._driver.session(database=self._database) as session:
            records = session.run(
                "MATCH (claim:Claim {projectId: $projectId, buildId: $buildId}) "
                "WHERE claim.status = 'ACCEPTED' AND claim.valid = true "
                "AND claim.active = true RETURN DISTINCT claim.predicate AS predicate",
                **self._scope(project_id, build_id),
            )
            return frozenset(str(record["predicate"]) for record in records)

    def retrieve_linear_plan(
        self,
        project_id: UUID,
        build_id: UUID,
        plan: CompiledPlan,
        root_vector: tuple[float, ...],
        step_vectors: tuple[tuple[float, ...], ...],
        *,
        embedding_model: str,
        evidence_limit: int,
        candidate_budget: int,
        root_linking_method_id: str = "research-v1-verified-name-v1",
        root_max_seeds: int = 1,
        question_vector: tuple[float, ...] | None = None,
    ) -> PlanRetrievalResult:
        self._assert_scope(project_id, build_id)
        if len(step_vectors) != len(plan.steps):
            raise GraphValidationError("one compatible query vector is required per plan step")
        compatibility = self._embedding_compatibility(project_id, build_id)
        if compatibility is None:
            raise GraphValidationError("active build has no complete Triple Context embeddings")
        stored_model, stored_dimension = compatibility
        if stored_model != embedding_model or any(
            len(vector) != stored_dimension for vector in (root_vector, *step_vectors)
        ):
            raise GraphValidationError("query/document embedding compatibility preflight failed")
        if question_vector is not None and len(question_vector) != stored_dimension:
            raise GraphValidationError("SciGraph Q7 question vector dimension differs from build")
        root_ids, failure = self._resolve_roots(
            project_id,
            build_id,
            plan.root_mention,
            root_vector,
            plan.steps[0],
            step_vectors[0],
            embedding_model,
            stored_dimension,
            root_linking_method_id,
            root_max_seeds,
        )
        if not root_ids:
            return PlanRetrievalResult(
                (),
                None,
                0,
                failure,
                0,
                root_linking_method_id,
            )

        params: dict[str, Any] = {
            **self._scope(project_id, build_id),
            "rootIds": list(root_ids),
            "embeddingModel": embedding_model,
            "embeddingDimension": stored_dimension,
            "candidateBudget": candidate_budget,
        }
        patterns: list[str] = []
        conditions: list[str] = []
        semantic_terms: list[str] = []
        quality_terms: list[str] = []
        flow_terms: list[str] = []
        for index, (step, vector) in enumerate(zip(plan.steps, step_vectors, strict=True)):
            left = f"entity{index}"
            right = f"entity{index + 1}"
            link = f"link{index}"
            claim = f"claim{index}"
            embedding = f"embedding{index}"
            if step.direction is Direction.OUTGOING:
                pattern = f"({left})-[{link}:CLAIM_LINK]->({right}:Entity)"
            elif step.direction is Direction.INCOMING:
                pattern = f"({left})<-[{link}:CLAIM_LINK]-({right}:Entity)"
            else:
                pattern = f"({left})-[{link}:CLAIM_LINK]-({right}:Entity)"
            patterns.extend(
                (
                    f"MATCH {pattern}",
                    f"MATCH ({embedding}:TripleContextEmbedding)-[:EMBEDS_CLAIM]->"
                    f"({claim}:Claim {{projectId: $projectId, buildId: $buildId, "
                    f"claimId: {link}.claimId}})",
                )
            )
            params[f"predicates{index}"] = list(step.candidate_predicates)
            params[f"entityTypes{index}"] = list(step.target_entity_types)
            params[f"polarity{index}"] = step.polarity
            params[f"modality{index}"] = step.modality
            params[f"contextTerms{index}"] = [term.casefold() for term in step.context_terms]
            params[f"targetConstraints{index}"] = [value for _, value in step.target_constraints]
            params[f"vector{index}"] = list(vector)
            conditions.extend(
                (
                    f"{link}.projectId = $projectId AND {link}.buildId = $buildId",
                    f"{link}.status = 'ACCEPTED' AND {link}.valid = true AND {link}.active = true",
                    f"{claim}.status = 'ACCEPTED' AND {claim}.valid = true "
                    f"AND {claim}.active = true",
                    f"{embedding}.stale = false AND {embedding}.representation = 'TRIPLE_CONTEXT'",
                    f"{embedding}.model = $embeddingModel AND "
                    f"{embedding}.dimension = $embeddingDimension",
                    f"{link}.predicate IN $predicates{index}",
                    f"(size($entityTypes{index}) = 0 OR {right}.entityType IN $entityTypes{index})",
                    f"($polarity{index} IS NULL OR {claim}.polarity = $polarity{index})",
                    f"($modality{index} IS NULL OR {claim}.modality = $modality{index})",
                    f"all(term IN $contextTerms{index} WHERE "
                    f"toLower(coalesce({claim}.context, '')) CONTAINS term)",
                    f"all(value IN $targetConstraints{index} WHERE "
                    f"toLower({right}.canonicalName) = toLower(value))",
                )
            )
            semantic_terms.append(
                f"(vector.similarity.cosine({embedding}.vector, $vector{index}) + 1.0) / 2.0"
            )
            quality_terms.append(f"coalesce({claim}.quality, 0.0)")
            flow_terms.append(f"coalesce({link}.resourceFlow, 0.0)")
        node_names = ", ".join(f"entity{index}" for index in range(len(plan.steps) + 1))
        claim_ids = ", ".join(f"link{index}.claimId" for index in range(len(plan.steps)))
        predicate_keys = ", ".join(f"claim{index}.predicateKey" for index in range(len(plan.steps)))
        terminal = f"entity{len(plan.steps)}"
        cypher = "\n".join(
            (
                "MATCH (entity0:Entity {projectId: $projectId, buildId: $buildId, "
                "active: true}) WHERE entity0.entityId IN $rootIds",
                *patterns,
                "WITH * WHERE " + "\n  AND ".join(conditions),
                f"AND all(node IN [{node_names}] WHERE "
                f"single(other IN [{node_names}] WHERE other = node))",
                f"RETURN entity0.entityId AS rootId, entity0.canonicalName AS rootName, "
                f"{terminal}.entityId AS targetId, "
                f"{terminal}.canonicalName AS targetName, "
                f"{terminal}.aliases AS targetAliases, "
                f"[{claim_ids}] AS claimIds, [{predicate_keys}] AS predicateKeys, "
                f"[{', '.join(semantic_terms)}] AS semanticScores, "
                f"[{', '.join(quality_terms)}] AS qualityScores, "
                f"reduce(flow = 0.0, value IN [{', '.join(flow_terms)}] | flow + value) "
                "AS resourceFlow",
                "LIMIT $candidateBudget",
            )
        )
        with self._driver.session(database=self._database) as session:
            raw = [dict(record) for record in session.run(cypher, **params)]
        if not raw:
            return PlanRetrievalResult(
                (),
                root_ids[0],
                0,
                "NO_VALID_PATH",
                len(root_ids),
                root_linking_method_id,
            )
        flow_values = [float(item["resourceFlow"]) for item in raw]
        flow_min, flow_max = min(flow_values), max(flow_values)
        chunk_scores: dict[str, float] = {}
        if question_vector is not None:
            claim_ids_for_chunks = list(
                dict.fromkeys(str(claim_id) for item in raw for claim_id in item["claimIds"])
            )
            with self._driver.session(database=self._database) as session:
                scores = session.run(
                    """
                    MATCH (claim:Claim {projectId: $projectId, buildId: $buildId})
                    WHERE claim.claimId IN $claimIds
                    MATCH (claim)-[:SUPPORTED_BY]->(evidence:Evidence)
                    MATCH (chunk:GraphAuxEmbedding {projectId: $projectId,
                          buildId: $buildId, kind: 'CHUNK_TEXT', stale: false,
                          model: $model, dimension: $dimension})
                    WHERE chunk.ownerId = evidence.chunkId
                    RETURN claim.claimId AS claimId,
                           max((vector.similarity.cosine(chunk.vector, $vector) + 1.0) / 2.0)
                           AS score
                    """,
                    **self._scope(project_id, build_id),
                    claimIds=claim_ids_for_chunks,
                    model=embedding_model,
                    dimension=stored_dimension,
                    vector=list(question_vector),
                )
                chunk_scores = {str(row["claimId"]): float(row["score"]) for row in scores}
        ranked: list[tuple[float, str, str, list[str]]] = []
        path_by_key: dict[tuple[str, str], GraphPathCandidate] = {}
        for item in raw:
            flow = float(item["resourceFlow"])
            flow_norm = 0.5 if flow_max == flow_min else (flow - flow_min) / (flow_max - flow_min)
            semantics = [float(value) for value in item["semanticScores"]]
            qualities = [float(value) for value in item["qualityScores"]]
            semantic = sum(semantics) / len(semantics)
            quality = min(qualities)
            ids = [str(value) for value in item["claimIds"]]
            if question_vector is None:
                final = 0.25 * flow_norm + 0.50 * semantic + 0.25 * quality
            else:
                if any(claim_id not in chunk_scores for claim_id in ids):
                    raise GraphValidationError("SciGraph Q7 is missing a Claim chunk vector")
                chunk_sim = sum(chunk_scores[claim_id] for claim_id in ids) / len(ids)
                final = 0.30 * flow_norm + 0.55 * semantic + 0.15 * chunk_sim
            root_id, chain_key = str(item["rootId"]), "|".join(ids)
            ranked.append((final, root_id, chain_key, ids))
            path_by_key[(root_id, chain_key)] = GraphPathCandidate(
                root_id,
                str(item["rootName"]),
                str(item["targetId"]),
                str(item["targetName"]),
                tuple(ids),
                tuple(str(value or "") for value in item["predicateKeys"]),
                final,
                tuple(str(value) for value in (item["targetAliases"] or ())),
            )
        ranked.sort(key=lambda item: (-item[0], item[1], item[2]))
        selected_ids: list[str] = []
        for _, _, _, ids in ranked:
            for claim_id in ids:
                if claim_id not in selected_ids:
                    selected_ids.append(claim_id)
                if len(selected_ids) >= evidence_limit:
                    break
            if len(selected_ids) >= evidence_limit:
                break
        contexts = self._claim_contexts(project_id, build_id, selected_ids)
        return PlanRetrievalResult(
            contexts,
            ranked[0][1],
            len(raw),
            root_candidate_count=len(root_ids),
            root_linking_method_id=root_linking_method_id,
            paths=tuple(path_by_key[(root, chain)] for _, root, chain, _ in ranked),
        )

    def _embedding_compatibility(self, project_id: UUID, build_id: UUID) -> tuple[str, int] | None:
        with self._driver.session(database=self._database) as session:
            records = list(
                session.run(
                    "MATCH (embedding:TripleContextEmbedding {projectId: $projectId, "
                    "buildId: $buildId, stale: false}) RETURN DISTINCT embedding.model AS model, "
                    "embedding.dimension AS dimension",
                    **self._scope(project_id, build_id),
                )
            )
        if not records:
            return None
        if len(records) != 1:
            raise GraphValidationError(
                "active build has inconsistent Triple Context embedding signatures"
            )
        return str(records[0]["model"]), int(records[0]["dimension"])

    def _resolve_roots(
        self,
        project_id: UUID,
        build_id: UUID,
        mention: str,
        root_vector: tuple[float, ...],
        first_step: CompiledStep,
        first_step_vector: tuple[float, ...],
        embedding_model: str,
        embedding_dimension: int,
        method_id: str,
        max_seeds: int,
    ) -> tuple[tuple[str, ...], str | None]:
        if method_id not in {
            "research-v1-verified-name-v1",
            "research-v2-triple-first-v1",
        }:
            raise GraphValidationError("unsupported QA root-linking method")
        scope = self._scope(project_id, build_id)
        with self._driver.session(database=self._database) as session:
            exact = list(
                session.run(
                    "MATCH (entity:Entity {projectId: $projectId, buildId: $buildId, "
                    "active: true}) WHERE toLower(entity.canonicalName) = toLower($mention) "
                    "OR any(alias IN coalesce(entity.aliases, []) WHERE "
                    "toLower(alias) = toLower($mention)) RETURN DISTINCT entity.entityId AS id",
                    **scope,
                    mention=mention,
                )
            )
            triple_candidates = (
                self._triple_root_candidates(
                    session,
                    scope,
                    mention,
                    root_vector,
                    first_step_vector,
                    embedding_model,
                    embedding_dimension,
                )
                if method_id == "research-v2-triple-first-v1"
                else ()
            )
            if len(exact) == 1:
                return (str(exact[0]["id"]),), None
            if len(exact) > 1:
                if method_id == "research-v1-verified-name-v1":
                    return (), "AMBIGUOUS_SEED_ENTITY"
                exact_ids = tuple(sorted(str(item["id"]) for item in exact))
                claim_scores = {candidate[0]: candidate[1] for candidate in triple_candidates}
                ranked = sorted(
                    exact_ids,
                    key=lambda entity_id: (
                        entity_id not in claim_scores,
                        -claim_scores.get(entity_id, 0.0),
                        entity_id,
                    ),
                )
                return tuple(ranked[:max_seeds]), None
            if method_id == "research-v2-triple-first-v1":
                soft = [candidate for candidate in triple_candidates if candidate[2] >= 0.75]
                if soft:
                    soft.sort(key=lambda item: (-item[1], -item[2], item[0]))
                    return (soft[0][0],), None
            if len(_normalized_name(mention)) < 4:
                return (), "NO_SEED_ENTITY"
            candidates = list(
                session.run(
                    "MATCH (entity:Entity {projectId: $projectId, buildId: $buildId, "
                    "active: true}) "
                    "OPTIONAL MATCH (nameVector:GraphAuxEmbedding {projectId: $projectId, "
                    "buildId: $buildId, kind: 'ENTITY_NAME', stale: false, "
                    "model: $embeddingModel, dimension: $embeddingDimension}) "
                    "WHERE nameVector.ownerId = entity.entityId "
                    "RETURN entity.entityId AS id, entity.canonicalName AS name, "
                    "entity.aliases AS aliases, "
                    "max(vector.similarity.cosine(nameVector.vector, $rootVector)) AS cosine "
                    "ORDER BY entity.entityId",
                    **scope,
                    embeddingModel=embedding_model,
                    embeddingDimension=embedding_dimension,
                    rootVector=list(root_vector),
                )
            )
        scored: list[tuple[float, str]] = []
        normalized = _normalized_name(mention)
        for candidate in candidates:
            names = [str(candidate["name"]), *(candidate["aliases"] or [])]
            lexical = max(_jaro_winkler(normalized, _normalized_name(name)) for name in names)
            cosine = candidate.get("cosine")
            score = (
                0.7 * ((float(cosine) + 1.0) / 2.0) + 0.3 * lexical
                if method_id == "research-v2-triple-first-v1" and cosine is not None
                else lexical
            )
            scored.append((score, str(candidate["id"])))
        scored.sort(key=lambda item: (-item[0], item[1]))
        minimum = 0.75 if method_id == "research-v2-triple-first-v1" else 0.82
        if not scored or scored[0][0] < minimum:
            return (), "NO_SEED_ENTITY"
        margin = 0.0
        if len(scored) > 1 and scored[0][0] - scored[1][0] <= margin:
            return (), "AMBIGUOUS_SEED_ENTITY"
        return (scored[0][1],), None

    def _triple_root_candidates(
        self,
        session: Any,
        scope: dict[str, str],
        mention: str,
        root_vector: tuple[float, ...],
        step_vector: tuple[float, ...],
        embedding_model: str,
        embedding_dimension: int,
    ) -> tuple[tuple[str, float, float], ...]:
        """Q4: rank root endpoints of the top Triple Context claims before name fallback."""
        records = session.run(
            """
            MATCH (embedding:TripleContextEmbedding {projectId: $projectId,
                  buildId: $buildId, stale: false, representation: 'TRIPLE_CONTEXT',
                  model: $model, dimension: $dimension})-[:EMBEDS_CLAIM]->
                  (claim:Claim {projectId: $projectId, buildId: $buildId,
                  status: 'ACCEPTED', valid: true, active: true})
            WITH claim, (vector.similarity.cosine(embedding.vector, $stepVector) + 1.0) / 2.0
                 AS claimScore ORDER BY claimScore DESC, claim.claimId LIMIT 20
            MATCH (subject:Entity {projectId: $projectId, buildId: $buildId,
                  entityId: claim.subjectEntityId, active: true})
            MATCH (object:Entity {projectId: $projectId, buildId: $buildId,
                  entityId: claim.objectEntityId, active: true})
            UNWIND [subject, object] AS entity
            OPTIONAL MATCH (nameVector:GraphAuxEmbedding {projectId: $projectId,
                  buildId: $buildId, kind: 'ENTITY_NAME', stale: false,
                  model: $model, dimension: $dimension})
            WHERE nameVector.ownerId = entity.entityId
            RETURN entity.entityId AS id, entity.canonicalName AS name,
                   entity.aliases AS aliases, claimScore,
                   max(vector.similarity.cosine(nameVector.vector, $rootVector)) AS nameCos
            """,
            **scope,
            model=embedding_model,
            dimension=embedding_dimension,
            rootVector=list(root_vector),
            stepVector=list(step_vector),
        )
        candidates: dict[str, tuple[float, float]] = {}
        normalized = _normalized_name(mention)
        for row in records:
            entity_id = str(row["id"])
            names = [str(row["name"]), *(row["aliases"] or [])]
            lexical = max(_jaro_winkler(normalized, _normalized_name(name)) for name in names)
            cosine = row["nameCos"]
            name_score = (
                0.7 * (float(cosine) + 1.0) / 2.0 + 0.3 * lexical if cosine is not None else lexical
            )
            claim_score = float(row["claimScore"])
            previous = candidates.get(entity_id)
            if previous is None or claim_score > previous[0]:
                candidates[entity_id] = (claim_score, name_score)
        return tuple((entity_id, *scores) for entity_id, scores in candidates.items())

    def _rank_exact_roots(
        self,
        session: Any,
        scope: dict[str, str],
        exact_ids: tuple[str, ...],
        step: CompiledStep,
        vector: tuple[float, ...],
        embedding_model: str,
        embedding_dimension: int,
    ) -> tuple[str, ...]:
        if step.direction is Direction.OUTGOING:
            pattern = "(root)-[link:CLAIM_LINK]->(target:Entity)"
        elif step.direction is Direction.INCOMING:
            pattern = "(root)<-[link:CLAIM_LINK]-(target:Entity)"
        else:
            pattern = "(root)-[link:CLAIM_LINK]-(target:Entity)"
        records = session.run(
            f"""
            MATCH (root:Entity {{projectId: $projectId, buildId: $buildId, active: true}})
            WHERE root.entityId IN $rootIds
            MATCH {pattern}
            MATCH (embedding:TripleContextEmbedding)-[:EMBEDS_CLAIM]->
                  (claim:Claim {{projectId: $projectId, buildId: $buildId,
                  claimId: link.claimId}})
            WHERE target.projectId = $projectId AND target.buildId = $buildId
              AND coalesce(target.active, true)
              AND link.projectId = $projectId AND link.buildId = $buildId
              AND link.status = 'ACCEPTED' AND link.valid = true AND link.active = true
              AND claim.status = 'ACCEPTED' AND claim.valid = true AND claim.active = true
              AND embedding.stale = false AND embedding.representation = 'TRIPLE_CONTEXT'
              AND embedding.model = $embeddingModel
              AND embedding.dimension = $embeddingDimension
              AND link.predicate IN $predicates
              AND (size($entityTypes) = 0 OR target.entityType IN $entityTypes)
              AND ($polarity IS NULL OR claim.polarity = $polarity)
              AND ($modality IS NULL OR claim.modality = $modality)
              AND all(term IN $contextTerms WHERE
                  toLower(coalesce(claim.context, '')) CONTAINS term)
            RETURN root.entityId AS id,
                   max((vector.similarity.cosine(embedding.vector, $vector) + 1.0) / 2.0)
                   AS score
            ORDER BY score DESC, id ASC
            """,
            **scope,
            rootIds=list(exact_ids),
            embeddingModel=embedding_model,
            embeddingDimension=embedding_dimension,
            predicates=list(step.candidate_predicates),
            entityTypes=list(step.target_entity_types),
            polarity=step.polarity,
            modality=step.modality,
            contextTerms=[term.casefold() for term in step.context_terms],
            vector=list(vector),
        )
        scored = [str(record["id"]) for record in records]
        return tuple((*scored, *(item for item in exact_ids if item not in scored)))

    def _claim_contexts(
        self, project_id: UUID, build_id: UUID, claim_ids: list[str]
    ) -> tuple[JsonObject, ...]:
        if not claim_ids:
            return ()
        cypher = """
            UNWIND range(0, size($claimIds) - 1) AS position
            MATCH (claim:Claim {projectId: $projectId, buildId: $buildId,
                  claimId: $claimIds[position]})-[:SUPPORTED_BY]->(evidence:Evidence)
            MATCH (subject:Entity {projectId: $projectId, buildId: $buildId,
                  entityId: claim.subjectEntityId}),
                  (object:Entity {projectId: $projectId, buildId: $buildId,
                  entityId: claim.objectEntityId})
            WITH position, claim, subject, object, collect(DISTINCT evidence{.*}) AS evidence
            RETURN claim{.*, subjectName: subject.canonicalName,
                         objectName: object.canonicalName, evidence: evidence} AS context
            ORDER BY position
        """
        with self._driver.session(database=self._database) as session:
            contexts = (
                _retrieval_context(dict(record["context"]))
                for record in session.run(
                    cypher,
                    **self._scope(project_id, build_id),
                    claimIds=claim_ids,
                )
            )
            return tuple(context for context in contexts if context is not None)

    def qa_path_contexts(
        self, project_id: UUID, build_id: UUID, claim_ids: list[str]
    ) -> tuple[JsonObject, ...]:
        self._assert_scope(project_id, build_id)
        return self._claim_contexts(project_id, build_id, claim_ids)

    def hidden_path_query_text(self, request: HiddenPathRequest) -> str:
        self._assert_scope(request.projectId, request.buildId)
        with self._driver.session(database=self._database) as session:
            record = session.run(
                "MATCH (source:Entity {projectId: $projectId, buildId: $buildId, "
                "entityId: $sourceId, active: true}), "
                "(target:Entity {projectId: $projectId, buildId: $buildId, "
                "entityId: $targetId, active: true}) "
                "RETURN source.canonicalName AS source, target.canonicalName AS target",
                **self._scope(request.projectId, request.buildId),
                sourceId=str(request.sourceEntityId),
                targetId=str(request.targetEntityId),
            ).single()
        if record is None:
            raise GraphScopeNotFoundError("hidden-path endpoints do not exist in requested scope")
        return "scientific connections across active graph"

    def hidden_paths(
        self,
        request: HiddenPathRequest,
        query_vector: tuple[float, ...],
        embedding_model: str,
        *,
        candidate_budget: int,
    ) -> JsonObject:
        self._assert_scope(request.projectId, request.buildId)
        skip = _decode_cursor(request.cursor)
        if request.maxHops < 2:
            return {
                "resultId": str(request.resultId),
                "buildId": str(request.buildId),
                "outcome": "NO_GROUNDED_PATH",
                "paths": [],
                "hasMore": False,
            }
        compatibility = self._embedding_compatibility(request.projectId, request.buildId)
        if compatibility is None:
            return {
                "resultId": str(request.resultId),
                "buildId": str(request.buildId),
                "outcome": "NO_GROUNDED_PATH",
                "paths": [],
                "hasMore": False,
            }
        if compatibility != (embedding_model, len(query_vector)):
            raise GraphValidationError("query/document embedding compatibility preflight failed")
        depth = request.maxHops
        cypher = f"""
            MATCH (source:Entity {{projectId: $projectId, buildId: $buildId,
                  entityId: $sourceId, active: true}}),
                  (target:Entity {{projectId: $projectId, buildId: $buildId,
                  entityId: $targetId, active: true}})
            MATCH path=(source)-[links:CLAIM_LINK*2..{depth}]-(target)
            WHERE all(link IN links WHERE link.projectId = $projectId AND link.buildId = $buildId
                  AND link.status = 'ACCEPTED' AND link.valid = true AND link.active = true
                  AND coalesce(link.evidenceCount, 0) > 0)
              AND all(node IN nodes(path) WHERE single(other IN nodes(path) WHERE other = node))
            WITH path, links, nodes(path) AS pathNodes
            UNWIND range(0, size(links)-1) AS position
            WITH path, links, pathNodes, position, links[position] AS link
            MATCH (embedding:TripleContextEmbedding)-[:EMBEDS_CLAIM]->
                  (claim:Claim {{projectId: $projectId, buildId: $buildId,
                  claimId: link.claimId}})
            WHERE embedding.projectId = $projectId AND embedding.buildId = $buildId
              AND embedding.model = $embeddingModel
              AND embedding.dimension = $embeddingDimension
              AND embedding.representation = 'TRIPLE_CONTEXT' AND embedding.stale = false
              AND claim.status = 'ACCEPTED' AND claim.valid = true AND claim.active = true
              AND EXISTS {{ MATCH (claim)-[:SUPPORTED_BY]->(:Evidence) }}
            WITH path, links, pathNodes, position, claim,
                 (vector.similarity.cosine(embedding.vector, $queryVector) + 1.0) / 2.0
                 AS semantic
            ORDER BY position
            WITH path, links, pathNodes, collect(semantic) AS semanticScores,
                 collect(claim.claimId) AS claimIds
            WHERE size(claimIds) = size(links)
            RETURN claimIds, semanticScores,
                   [node IN pathNodes | node.entityId] AS entityIds,
                   [link IN links | link.predicate] AS predicates,
                   reduce(quality = 1.0, link IN links |
                      CASE WHEN coalesce(link.quality, 0.0) < quality
                           THEN coalesce(link.quality, 0.0) ELSE quality END) AS quality,
                   reduce(flow = 0.0, link IN links |
                      flow + coalesce(link.resourceFlow, 0.0)) AS resourceFlow
            ORDER BY 0.25 * CASE WHEN resourceFlow <= 0.0 THEN 0.0
                           ELSE resourceFlow / (1.0 + resourceFlow) END
                   + 0.50 * reduce(total = 0.0, value IN semanticScores | total + value)
                            / size(semanticScores)
                   + 0.25 * quality DESC,
                     size(claimIds) ASC, claimIds ASC, entityIds ASC
            LIMIT $candidateBudget
        """
        with self._driver.session(database=self._database) as session:
            records = [
                dict(record)
                for record in session.run(
                    cypher,
                    **self._scope(request.projectId, request.buildId),
                    sourceId=str(request.sourceEntityId),
                    targetId=str(request.targetEntityId),
                    embeddingModel=embedding_model,
                    embeddingDimension=len(query_vector),
                    queryVector=list(query_vector),
                    candidateBudget=candidate_budget,
                )
            ]
        ranked = [
            (_hidden_path_score(record), _hidden_path_stable_id(record), record)
            for record in records
        ]
        ranked.sort(key=lambda item: (-item[0], item[1]))
        selected = ranked[skip : skip + request.maxPaths]
        has_more = len(ranked) > skip + request.maxPaths
        claim_ids = list(
            dict.fromkeys(
                str(claim_id) for _, _, record in selected for claim_id in record["claimIds"]
            )
        )
        contexts = {
            str(context["claimId"]): context
            for context in self._claim_contexts(request.projectId, request.buildId, claim_ids)
        }
        entity_labels = _context_entity_labels(contexts.values())
        paths: list[JsonObject] = []
        for index, (score, _, record) in enumerate(selected):
            ids = [str(value) for value in record["claimIds"]]
            entities = [str(value) for value in record["entityIds"]]
            predicates = [str(value) for value in record["predicates"]]
            hops: list[JsonObject] = []
            for position, claim_id in enumerate(ids):
                evidence = contexts.get(claim_id, {}).get("evidence", [])
                hops.append(
                    {
                        "fromEntityId": entities[position],
                        "fromEntity": entity_labels.get(entities[position], entities[position]),
                        "relationType": predicates[position],
                        "toEntityId": entities[position + 1],
                        "toEntity": entity_labels.get(
                            entities[position + 1], entities[position + 1]
                        ),
                        "assertionId": claim_id,
                        "evidence": [
                            _evidence(item) for item in evidence if isinstance(item, dict)
                        ],
                    }
                )
            paths.append(
                {
                    "rank": skip + index + 1,
                    "score": score,
                    "explanation": "Evidence-grounded candidate path; not proof of causality.",
                    "hops": hops,
                }
            )
        return {
            "resultId": str(request.resultId),
            "buildId": str(request.buildId),
            "outcome": "PATHS_FOUND" if paths else "NO_GROUNDED_PATH",
            "paths": paths,
            "hasMore": has_more,
            **({"nextCursor": f"v1:{skip + request.maxPaths}"} if has_more else {}),
        }

    def hidden_path_overview(
        self,
        request: HiddenPathOverviewRequest,
        *,
        candidate_budget: int,
    ) -> JsonObject:
        self._assert_scope(request.projectId, request.buildId)
        skip = _decode_cursor(request.cursor)
        if request.maxHops < 2:
            return {
                "resultId": str(request.resultId),
                "buildId": str(request.buildId),
                "outcome": "NO_GROUNDED_PATH",
                "paths": [],
                "hasMore": False,
            }
        with self._driver.session(database=self._database) as session:
            degree_rows = session.run(
                "MATCH (entity:Entity {projectId: $projectId, buildId: $buildId, "
                "active: true})-[link:CLAIM_LINK]-() "
                "WHERE link.projectId = $projectId AND link.buildId = $buildId "
                "AND link.status = 'ACCEPTED' AND link.valid = true "
                "AND link.active = true AND coalesce(link.evidenceCount, 0) > 0 "
                "RETURN entity.entityId AS entityId, count(DISTINCT link) AS degree",
                **self._scope(request.projectId, request.buildId),
            )
            degrees = {str(row["entityId"]): int(row["degree"]) for row in degree_rows}
        hubs = sorted(degrees, key=lambda entity_id: (-degrees[entity_id], entity_id))[:30]
        if not hubs:
            return {
                "resultId": str(request.resultId),
                "buildId": str(request.buildId),
                "outcome": "NO_GROUNDED_PATH",
                "paths": [],
                "hasMore": False,
            }
        depth = request.maxHops
        cypher = f"""
            UNWIND range(0, size($hubIds) - 1) AS hubIndex
            WITH hubIndex, $hubIds[hubIndex] AS hubId
            MATCH (hub:Entity {{projectId: $projectId, buildId: $buildId,
                  entityId: hubId, active: true}})
            CALL (hub) {{
                MATCH path=(hub)-[links:CLAIM_LINK*2..{depth}]-(target:Entity
                      {{projectId: $projectId, buildId: $buildId, active: true}})
                WHERE all(link IN links WHERE link.projectId = $projectId
                      AND link.buildId = $buildId AND link.status = 'ACCEPTED'
                      AND link.valid = true AND link.active = true
                      AND coalesce(link.evidenceCount, 0) > 0)
                  AND all(node IN nodes(path)
                      WHERE single(other IN nodes(path) WHERE other = node))
                RETURN [link IN links | link.claimId] AS claimIds,
                       [node IN nodes(path) | node.entityId] AS entityIds,
                       [link IN links | link.predicate] AS predicates,
                       reduce(quality = 1.0, link IN links |
                           CASE WHEN coalesce(link.quality, 0.0) < quality
                                THEN coalesce(link.quality, 0.0) ELSE quality END) AS quality
                LIMIT $perHubBudget
            }}
            RETURN hubId, claimIds, entityIds, predicates, quality
            ORDER BY hubIndex
        """
        with self._driver.session(database=self._database) as session:
            records = [
                dict(record)
                for record in session.run(
                    cypher,
                    **self._scope(request.projectId, request.buildId),
                    hubIds=hubs,
                    perHubBudget=max(20, candidate_budget // 2),
                )
            ]
        unique: dict[str, dict[str, Any]] = {}
        for record in records:
            claims = [str(value) for value in record["claimIds"]]
            key = min("|".join(claims), "|".join(reversed(claims)))
            unique.setdefault(key, record)
        ranked = sorted(
            (
                (_overview_connectivity_score(record, degrees), key, record)
                for key, record in unique.items()
            ),
            key=lambda item: (-item[0], item[1]),
        )
        diversified: list[tuple[float, str, dict[str, Any]]] = []
        per_hub: dict[str, int] = {}
        hub_cap = max(2, candidate_budget // 10)
        for item in ranked:
            hub_id = str(item[2]["hubId"])
            if per_hub.get(hub_id, 0) >= hub_cap:
                continue
            per_hub[hub_id] = per_hub.get(hub_id, 0) + 1
            diversified.append(item)
            if len(diversified) >= candidate_budget:
                break
        ranked = diversified
        selected = ranked[skip : skip + request.maxPaths]
        has_more = len(ranked) > skip + request.maxPaths
        claim_ids = list(
            dict.fromkeys(
                str(claim_id) for _, _, record in selected for claim_id in record["claimIds"]
            )
        )
        contexts = {
            str(context["claimId"]): context
            for context in self._claim_contexts(request.projectId, request.buildId, claim_ids)
        }
        entity_labels = _context_entity_labels(contexts.values())
        paths: list[JsonObject] = []
        for index, (score, _, record) in enumerate(selected):
            ids = [str(value) for value in record["claimIds"]]
            entities = [str(value) for value in record["entityIds"]]
            predicates = [str(value) for value in record["predicates"]]
            hops: list[JsonObject] = []
            for position, claim_id in enumerate(ids):
                evidence = contexts.get(claim_id, {}).get("evidence", [])
                hops.append(
                    {
                        "fromEntityId": entities[position],
                        "fromEntity": entity_labels.get(entities[position], entities[position]),
                        "relationType": predicates[position],
                        "toEntityId": entities[position + 1],
                        "toEntity": entity_labels.get(
                            entities[position + 1], entities[position + 1]
                        ),
                        "assertionId": claim_id,
                        "evidence": [
                            _evidence(item) for item in evidence if isinstance(item, dict)
                        ],
                    }
                )
            paths.append(
                {
                    "rank": skip + index + 1,
                    "score": score,
                    "scoreMethod": "connected-entities-v1",
                    "explanation": "Evidence-grounded overview candidate; not proof of causality.",
                    "hops": hops,
                }
            )
        return {
            "resultId": str(request.resultId),
            "buildId": str(request.buildId),
            "outcome": "PATHS_FOUND" if paths else "NO_GROUNDED_PATH",
            "paths": paths,
            "hasMore": has_more,
            **({"nextCursor": f"v1:{skip + request.maxPaths}"} if has_more else {}),
        }

    def search_assertions(self, request: AssertionSearchRequest) -> JsonObject:
        self._assert_scope(request.projectId, request.buildId)
        cypher = """
            MATCH (claim:Claim {projectId: $projectId, buildId: $buildId})
            WHERE ($status IS NULL OR claim.status = $status)
              AND claim.valid = true
              AND ((claim.status = 'ACCEPTED' AND claim.active = true)
                   OR claim.status = 'NEEDS_REVIEW')
              AND ($searchText IS NULL
                   OR toLower(claim.predicate) CONTAINS toLower($searchText)
                   OR toLower(coalesce(claim.context, '')) CONTAINS toLower($searchText))
            OPTIONAL MATCH (claim)-[:SUPPORTED_BY]->(evidence:Evidence)
            WITH claim, collect(DISTINCT evidence{.*}) AS evidence
            ORDER BY claim.claimId
            SKIP $skip LIMIT $size
            RETURN claim{.*, evidence: evidence} AS assertion
        """
        count_query = """
            MATCH (claim:Claim {projectId: $projectId, buildId: $buildId})
            WHERE ($status IS NULL OR claim.status = $status)
              AND claim.valid = true
              AND ((claim.status = 'ACCEPTED' AND claim.active = true)
                   OR claim.status = 'NEEDS_REVIEW')
              AND ($searchText IS NULL
                   OR toLower(claim.predicate) CONTAINS toLower($searchText)
                   OR toLower(coalesce(claim.context, '')) CONTAINS toLower($searchText))
            RETURN count(claim) AS total
        """
        params: dict[str, Any] = {
            **self._scope(request.projectId, request.buildId),
            "status": request.status.value if request.status else None,
            "searchText": request.query,
            "skip": request.page * request.size,
            "size": request.size,
        }
        with self._driver.session(database=self._database) as session:
            items = [
                _graph_assertion(dict(record["assertion"]))
                for record in session.run(cypher, **params)
            ]
            total = int(session.run(count_query, **params).single(strict=True)["total"])
        pages = (total + request.size - 1) // request.size
        return {
            "items": items,
            "page": {
                "page": request.page,
                "size": request.size,
                "totalElements": total,
                "totalPages": pages,
                "first": request.page == 0,
                "last": request.page + 1 >= pages,
            },
        }

    def acceptance_embedding_input(self, request: CurationRequest) -> AcceptanceEmbeddingInput:
        if request.actionType is not CurationActionType.ACCEPT_EXISTING_ASSERTION:
            raise GraphValidationError(
                "acceptance embedding is only valid for assertion acceptance"
            )
        self._assert_scope(request.projectId, request.buildId)
        payload_hash = sha256(request.model_dump_json().encode()).hexdigest()
        with self._driver.session(database=self._database) as session:
            prior = session.run(
                "MATCH (effect:CurationEffect {actionId: $actionId}) "
                "RETURN effect.payloadHash AS payloadHash, effect.status AS status",
                actionId=str(request.actionId),
            ).single()
            if prior:
                if prior["payloadHash"] != payload_hash:
                    raise GraphConflictError("actionId was reused with a different payload")
                return AcceptanceEmbeddingInput("", "", 0, str(prior["status"]))
            record = session.run(
                """
                MATCH (claim:Claim {projectId: $projectId, buildId: $buildId,
                      claimId: $claimId, status: 'NEEDS_REVIEW', valid: true})
                      -[:SUPPORTED_BY]->(evidence:Evidence),
                      (subject:Entity {projectId: $projectId, buildId: $buildId,
                      entityId: claim.subjectEntityId, active: true}),
                      (object:Entity {projectId: $projectId, buildId: $buildId,
                      entityId: claim.objectEntityId, active: true})
                WITH claim, subject, object, collect(DISTINCT evidence) AS evidence
                WHERE size(evidence) = 1
                WITH claim, subject, object, evidence[0] AS evidenceUnit
                MATCH (reference:TripleContextEmbedding {projectId: $projectId,
                      buildId: $buildId, stale: false})
                RETURN claim{.*} AS claim, subject{.*} AS subject, object{.*} AS object,
                       evidenceUnit{.*} AS evidence, reference.model AS model,
                       reference.dimension AS dimension
                LIMIT 1
                """,
                **self._scope(request.projectId, request.buildId),
                claimId=str(request.targetId),
            ).single()
        if record is None:
            raise GraphValidationError(
                "assertion acceptance requires one valid evidence unit, active endpoints, "
                "and a compatible active-build embedding family"
            )
        claim = dict(record["claim"])
        subject = dict(record["subject"])
        object_ = dict(record["object"])
        evidence = dict(record["evidence"])
        triple = json.dumps(
            {
                "subject": {
                    "name": subject["canonicalName"],
                    "type": subject["entityType"],
                },
                "predicate": claim["predicate"],
                "object": {
                    "name": object_["canonicalName"],
                    "type": object_["entityType"],
                },
                "polarity": claim["polarity"],
                "modality": claim["modality"],
                "qualifiers": _json_properties(claim.get("qualifiersJson")),
                "context": claim.get("context", ""),
                "evidence": evidence["text"],
            },
            ensure_ascii=False,
            separators=(",", ":"),
            sort_keys=True,
        )
        return AcceptanceEmbeddingInput(triple, str(record["model"]), int(record["dimension"]))

    def curate(
        self,
        request: CurationRequest,
        acceptance_embedding: AcceptanceEmbedding | None = None,
    ) -> JsonObject:
        self._assert_scope(request.projectId, request.buildId)
        payload_hash = sha256(request.model_dump_json().encode()).hexdigest()
        with self._driver.session(database=self._database) as session:
            status = session.execute_write(
                self._curate_tx, request, payload_hash, acceptance_embedding
            )
        return {"actionId": str(request.actionId), "status": status}

    def _curate_tx(
        self,
        tx: ManagedTransaction,
        request: CurationRequest,
        payload_hash: str,
        acceptance_embedding: AcceptanceEmbedding | None,
    ) -> str:
        prior = tx.run(
            "MATCH (effect:CurationEffect {actionId: $actionId}) "
            "RETURN effect.payloadHash AS payloadHash, effect.status AS status",
            actionId=str(request.actionId),
        ).single()
        if prior:
            if prior["payloadHash"] != payload_hash:
                raise GraphConflictError("actionId was reused with a different payload")
            return str(prior["status"])
        if (
            request.actionType is CurationActionType.ACCEPT_EXISTING_ASSERTION
            and acceptance_embedding is None
        ):
            raise GraphValidationError("assertion acceptance requires a compatible embedding")
        changed = self._apply_curation(tx, request, acceptance_embedding)
        if changed != 1:
            raise GraphValidationError("curation target is absent or not in required state")
        tx.run(
            "CREATE (:CurationEffect {actionId: $actionId, projectId: $projectId, "
            "buildId: $buildId, payloadHash: $payloadHash, status: 'APPLIED', "
            "actionType: $actionType, appliedAt: datetime()})",
            actionId=str(request.actionId),
            payloadHash=payload_hash,
            actionType=request.actionType.value,
            **self._scope(request.projectId, request.buildId),
        ).consume()
        return "APPLIED"

    def validate_finding(self, request: FindingValidityRequest) -> JsonObject:
        try:
            self._assert_scope(request.projectId, request.buildId)
        except GraphScopeNotFoundError:
            return {"currentValidity": "UNABLE_TO_VERIFY", "checkError": "build unavailable"}
        with self._driver.session(database=self._database) as session:
            assertion_count = int(
                session.run(
                    "MATCH (claim:Claim {projectId: $projectId, buildId: $buildId}) "
                    "WHERE claim.claimId IN $ids AND claim.status = 'ACCEPTED' "
                    "AND claim.valid = true AND claim.active = true RETURN count(claim) AS count",
                    **self._scope(request.projectId, request.buildId),
                    ids=[str(value) for value in request.assertionIds],
                ).single(strict=True)["count"]
            )
            evidence_count = int(
                session.run(
                    "MATCH (evidence:Evidence {projectId: $projectId, buildId: $buildId}) "
                    "WHERE evidence.evidenceId IN $ids RETURN count(evidence) AS count",
                    **self._scope(request.projectId, request.buildId),
                    ids=[str(value) for value in request.evidenceUnitIds],
                ).single(strict=True)["count"]
            )
        supported = assertion_count == len(request.assertionIds) and evidence_count == len(
            request.evidenceUnitIds
        )
        return {"currentValidity": "STILL_SUPPORTED" if supported else "NO_LONGER_SUPPORTED"}

    def _assert_scope(self, project_id: UUID, build_id: UUID) -> None:
        with self._driver.session(database=self._database) as session:
            found = session.run(
                "MATCH (build:GraphBuild {projectId: $projectId, buildId: $buildId}) "
                "WHERE build.status IN ['READY', 'ACTIVE'] RETURN count(build) AS found",
                **self._scope(project_id, build_id),
            ).single(strict=True)["found"]
        if found != 1:
            raise GraphScopeNotFoundError("requested graph build is not ready in Project scope")

    @staticmethod
    def _scope(project_id: UUID, build_id: UUID) -> dict[str, Any]:
        return {"projectId": str(project_id), "buildId": str(build_id)}

    def _apply_curation(
        self,
        session: Any,
        request: CurationRequest,
        acceptance_embedding: AcceptanceEmbedding | None,
    ) -> int:
        scope = self._scope(request.projectId, request.buildId)
        target = str(request.targetId)
        if request.actionType is CurationActionType.DELETE_EXISTING_ENTITY:
            query = """
                MATCH (entity:Entity {projectId: $projectId, buildId: $buildId,
                      entityId: $targetId}) WHERE coalesce(entity.active, true)
                SET entity.active = false, entity.deletedByActionId = $actionId
                WITH entity
                OPTIONAL MATCH (entity)-[link:CLAIM_LINK]-()
                SET link.active = false, link.curatedByActionId = $actionId
                WITH entity
                OPTIONAL MATCH (claim:Claim {projectId: $projectId, buildId: $buildId})
                WHERE claim.subjectEntityId = entity.entityId
                   OR claim.objectEntityId = entity.entityId
                SET claim.active = false, claim.curatedByActionId = $actionId
                RETURN count(DISTINCT entity) AS changed
            """
        elif request.actionType is CurationActionType.DELETE_EXISTING_RELATION:
            query = """
                MATCH ()-[link:CLAIM_LINK {projectId: $projectId, buildId: $buildId,
                      claimId: $targetId}]->() WHERE link.active = true
                SET link.active = false, link.curatedByActionId = $actionId
                WITH link MATCH (claim:Claim {projectId: $projectId, buildId: $buildId,
                     claimId: $targetId}) SET claim.active = false,
                     claim.curatedByActionId = $actionId
                RETURN count(link) AS changed
            """
        elif request.actionType is CurationActionType.ACCEPT_EXISTING_ASSERTION:
            if acceptance_embedding is None:
                raise GraphValidationError("assertion acceptance requires a compatible embedding")
            query = """
                MATCH (claim:Claim {projectId: $projectId, buildId: $buildId,
                      claimId: $targetId, status: 'NEEDS_REVIEW', valid: true})
                      -[:SUPPORTED_BY]->(:Evidence)
                MATCH (reference:TripleContextEmbedding {projectId: $projectId,
                      buildId: $buildId, stale: false, model: $embeddingModel})
                WHERE reference.dimension = size($embeddingVector)
                WITH claim, head(collect(reference)) AS reference
                SET claim.status = 'ACCEPTED', claim.active = true,
                    claim.curatedByActionId = $actionId
                WITH claim, reference
                MATCH (subject:Entity {projectId: $projectId, buildId: $buildId,
                      entityId: claim.subjectEntityId}),
                      (object:Entity {projectId: $projectId, buildId: $buildId,
                      entityId: claim.objectEntityId})
                MERGE (subject)-[link:CLAIM_LINK {projectId: $projectId, buildId: $buildId,
                      claimId: claim.claimId}]->(object)
                SET link.sourceEntityId = subject.entityId, link.targetEntityId = object.entityId,
                    link.predicate = claim.predicate, link.status = 'ACCEPTED', link.valid = true,
                    link.active = true, link.quality = claim.quality,
                    link.evidenceCount = claim.evidenceCount
                CREATE (embedding:TripleContextEmbedding {projectId: $projectId,
                      buildId: $buildId, embeddingId: $embeddingId,
                      claimId: claim.claimId, inputHash: $embeddingInputHash,
                      inputText: $embeddingInputText, vector: $embeddingVector,
                      representation: 'TRIPLE_CONTEXT', provider: reference.provider,
                      model: reference.model, revision: reference.revision,
                      dimension: size($embeddingVector), normalized: true,
                      metric: 'cosine', stale: false})
                MERGE (embedding)-[:EMBEDS_CLAIM]->(claim)
                RETURN count(claim) AS changed
            """
        elif request.actionType is CurationActionType.WITHDRAW_ACCEPTED_ASSERTION:
            query = """
                MATCH (claim:Claim {projectId: $projectId, buildId: $buildId,
                      claimId: $targetId, status: 'ACCEPTED', active: true})
                SET claim.active = false, claim.curatedByActionId = $actionId
                WITH claim OPTIONAL MATCH ()-[link:CLAIM_LINK {projectId: $projectId,
                     buildId: $buildId, claimId: $targetId}]->()
                SET link.active = false, link.curatedByActionId = $actionId
                RETURN count(DISTINCT claim) AS changed
            """
        else:
            query = """
                MATCH (source:Entity {projectId: $projectId, buildId: $buildId,
                      entityId: $targetId}),
                      (target:Entity {projectId: $projectId, buildId: $buildId,
                      entityId: $mergeTargetId})
                WHERE source <> target AND coalesce(source.active, true)
                      AND coalesce(target.active, true)
                SET target.aliases = reduce(
                        aliases = coalesce(target.aliases, []),
                        alias IN coalesce(source.aliases, []) + [source.canonicalName] |
                        CASE WHEN alias IS NULL OR alias = target.canonicalName OR alias IN aliases
                             THEN aliases ELSE aliases + alias END),
                    target.paperMentions = reduce(
                        papers = coalesce(target.paperMentions, []),
                        paper IN coalesce(source.paperMentions, []) |
                        CASE WHEN paper IN papers THEN papers ELSE papers + paper END),
                    target.mergedEntityTypes = reduce(
                        types = coalesce(target.mergedEntityTypes, [target.entityType]),
                        entityType IN [source.entityType] |
                        CASE WHEN entityType IS NULL OR entityType IN types
                             THEN types ELSE types + entityType END),
                    target.curatedByActionId = $actionId
                WITH source, target
                OPTIONAL MATCH (source)-[outgoing:CLAIM_LINK]->(outTarget:Entity)
                FOREACH (_ IN CASE WHEN outgoing IS NOT NULL AND outTarget <> target
                                   THEN [1] ELSE [] END |
                    MERGE (target)-[replacement:CLAIM_LINK {projectId: $projectId,
                          buildId: $buildId, claimId: outgoing.claimId}]->(outTarget)
                    SET replacement = properties(outgoing),
                        replacement.sourceEntityId = target.entityId,
                        replacement.curatedByActionId = $actionId)
                FOREACH (_ IN CASE WHEN outgoing IS NOT NULL THEN [1] ELSE [] END |
                    SET outgoing.active = false, outgoing.curatedByActionId = $actionId)
                WITH DISTINCT source, target
                OPTIONAL MATCH (inSource:Entity)-[incoming:CLAIM_LINK]->(source)
                FOREACH (_ IN CASE WHEN incoming IS NOT NULL AND inSource <> target
                                   THEN [1] ELSE [] END |
                    MERGE (inSource)-[replacement:CLAIM_LINK {projectId: $projectId,
                          buildId: $buildId, claimId: incoming.claimId}]->(target)
                    SET replacement = properties(incoming),
                        replacement.targetEntityId = target.entityId,
                        replacement.curatedByActionId = $actionId)
                FOREACH (_ IN CASE WHEN incoming IS NOT NULL THEN [1] ELSE [] END |
                    SET incoming.active = false, incoming.curatedByActionId = $actionId)
                WITH DISTINCT source, target
                OPTIONAL MATCH (source)-[:SUBJECT_OF]->(subjectClaim:Claim)
                FOREACH (_ IN CASE WHEN subjectClaim IS NOT NULL
                                        AND subjectClaim.objectEntityId <> target.entityId
                                   THEN [1] ELSE [] END |
                    SET subjectClaim.subjectEntityId = target.entityId,
                        subjectClaim.curatedByActionId = $actionId)
                FOREACH (_ IN CASE WHEN subjectClaim IS NOT NULL
                                        AND subjectClaim.objectEntityId = target.entityId
                                   THEN [1] ELSE [] END |
                    SET subjectClaim.active = false,
                        subjectClaim.curatedByActionId = $actionId)
                FOREACH (_ IN CASE WHEN subjectClaim IS NOT NULL
                                        AND subjectClaim.objectEntityId <> target.entityId
                                   THEN [1] ELSE [] END |
                    MERGE (target)-[:SUBJECT_OF]->(subjectClaim))
                WITH DISTINCT source, target
                OPTIONAL MATCH (source)-[:OBJECT_OF]->(objectClaim:Claim)
                FOREACH (_ IN CASE WHEN objectClaim IS NOT NULL
                                        AND objectClaim.subjectEntityId <> target.entityId
                                   THEN [1] ELSE [] END |
                    SET objectClaim.objectEntityId = target.entityId,
                        objectClaim.curatedByActionId = $actionId)
                FOREACH (_ IN CASE WHEN objectClaim IS NOT NULL
                                        AND objectClaim.subjectEntityId = target.entityId
                                   THEN [1] ELSE [] END |
                    SET objectClaim.active = false,
                        objectClaim.curatedByActionId = $actionId)
                FOREACH (_ IN CASE WHEN objectClaim IS NOT NULL
                                        AND objectClaim.subjectEntityId <> target.entityId
                                   THEN [1] ELSE [] END |
                    MERGE (target)-[:OBJECT_OF]->(objectClaim))
                WITH DISTINCT source, target
                OPTIONAL MATCH (source)-[:MENTIONED_IN]->(mention:Evidence)
                FOREACH (_ IN CASE WHEN mention IS NOT NULL THEN [1] ELSE [] END |
                    MERGE (target)-[:MENTIONED_IN]->(mention))
                WITH DISTINCT source, target
                SET source.active = false, source.mergedInto = target.entityId,
                    source.curatedByActionId = $actionId
                RETURN count(DISTINCT source) AS changed
            """
        record = session.run(
            query,
            **scope,
            targetId=target,
            mergeTargetId=str(request.mergeTargetEntityId) if request.mergeTargetEntityId else None,
            actionId=str(request.actionId),
            embeddingId=str(uuid5(NAMESPACE_URL, f"triple-context:{request.targetId}")),
            embeddingInputHash=(
                sha256(acceptance_embedding.text.encode()).hexdigest()
                if acceptance_embedding
                else None
            ),
            embeddingInputText=acceptance_embedding.text if acceptance_embedding else None,
            embeddingVector=list(acceptance_embedding.vector) if acceptance_embedding else None,
            embeddingModel=acceptance_embedding.model if acceptance_embedding else None,
        ).single()
        return 0 if record is None else int(record["changed"])


def _node(value: dict[str, Any]) -> JsonObject:
    return {
        "id": value["entityId"],
        "buildId": value["buildId"],
        "nodeType": value.get("entityType", "UNKNOWN"),
        "label": value.get("canonicalName", ""),
        "aliases": value.get("aliases", []),
        "status": value.get("status", "ACTIVE"),
        "paperMentions": sorted(
            str(paper_id) for paper_id in value.get("paperMentions", []) if paper_id is not None
        ),
        "properties": value.get("properties", {}),
    }


def _edge(value: dict[str, Any]) -> JsonObject:
    return {
        "id": value["claimId"],
        "buildId": value["buildId"],
        "sourceId": value["sourceEntityId"],
        "targetId": value["targetEntityId"],
        "relationType": value.get("predicate", "RELATED_TO"),
        "status": value.get("status", "ACCEPTED"),
        "valid": bool(value.get("valid", False)),
        "active": bool(value.get("active", False)),
        "rankingScore": float(value.get("quality", 0.0)),
        "evidenceCount": int(value.get("evidenceCount", 1)),
    }


def _evidence(value: dict[str, Any]) -> JsonObject:
    evidence_id = value.get("id") or value.get("evidenceId")
    if evidence_id is None:
        raise KeyError("evidenceId")
    location = value.get("sourceLocation") or {
        key: value[key]
        for key in ("page", "section", "paragraph", "startOffset", "endOffset")
        if value.get(key) is not None
    }
    return {
        "id": evidence_id,
        "paperId": value["paperId"],
        "processingVersionId": value["processingVersionId"],
        "sourceLocation": location,
        "text": value["text"],
        "checksum": value["checksum"],
    }


def _retrieval_context(value: dict[str, Any]) -> JsonObject | None:
    try:
        UUID(str(value["claimId"]))
    except (KeyError, TypeError, ValueError):
        return None
    raw_evidence = value.get("evidence")
    if not isinstance(raw_evidence, list):
        return None
    evidence: list[JsonObject] = []
    for item in raw_evidence:
        if not isinstance(item, dict):
            continue
        try:
            UUID(str(item["evidenceId"]))
            UUID(str(item["paperId"]))
            UUID(str(item["processingVersionId"]))
            evidence.append(_evidence(item))
        except (KeyError, TypeError, ValueError):
            continue
    if not evidence:
        return None
    return {**value, "evidence": evidence}


def _context_entity_labels(contexts: Any) -> dict[str, str]:
    labels: dict[str, str] = {}
    for context in contexts:
        for id_key, name_key in (
            ("subjectEntityId", "subjectName"),
            ("objectEntityId", "objectName"),
        ):
            entity_id = context.get(id_key)
            name = context.get(name_key)
            if entity_id and name:
                labels[str(entity_id)] = str(name)
    return labels


def _graph_assertion(value: dict[str, Any]) -> JsonObject:
    return {
        "assertionId": value["claimId"],
        "subjectEntityId": value["subjectEntityId"],
        "predicate": value["predicate"],
        "objectEntityId": value["objectEntityId"],
        "status": value["status"],
        "valid": bool(value["valid"]),
        "active": bool(value["active"]),
        "qualifiers": _json_properties(value.get("qualifiersJson")),
        "evidence": [_evidence(item) for item in value.get("evidence", [])],
    }


def _assertion(
    value: dict[str, Any], evidence_by_id: dict[str, JsonObject] | None = None
) -> JsonObject:
    evidence = value.get("evidence", [])
    if evidence_by_id is not None:
        ids = value.get("evidenceIds", [])
        evidence = [evidence_by_id[item] for item in ids if item in evidence_by_id]
    return {
        "id": value["claimId"],
        "buildId": value["buildId"],
        "subjectEntityId": value["subjectEntityId"],
        "relationType": value["predicate"],
        "objectEntityId": value["objectEntityId"],
        "rankingScore": float(value.get("quality", 0.0)),
        "status": value["status"],
        "valid": bool(value["valid"]),
        "active": bool(value["active"]),
        "qualifiers": _json_properties(value.get("qualifiersJson")),
        "evidence": (
            evidence if evidence_by_id is not None else [_evidence(item) for item in evidence]
        ),
    }


def _decode_cursor(cursor: str | None) -> int:
    if cursor is None:
        return 0
    prefix, separator, value = cursor.partition(":")
    if prefix != "v1" or separator != ":" or not value.isdigit():
        raise GraphValidationError("unsupported hidden-path cursor")
    return int(value)


def _hidden_path_score(record: dict[str, Any]) -> float:
    """Return a scope-independent score so overview and pair results are comparable."""
    flow = max(float(record["resourceFlow"]), 0.0)
    normalized_flow = flow / (1.0 + flow)
    semantic_scores = [float(value) for value in record["semanticScores"]]
    semantic = sum(semantic_scores) / len(semantic_scores)
    quality = float(record["quality"])
    return 0.25 * normalized_flow + 0.50 * semantic + 0.25 * quality


def _overview_connectivity_score(record: dict[str, Any], degrees: dict[str, int]) -> float:
    """Rank evidence-backed overview paths by the connectedness of every entity on the path."""
    entity_ids = [str(value) for value in record["entityIds"]]
    if not entity_ids:
        return 0.0
    connectivity = sum(
        degree / (degree + 10.0)
        for entity_id in entity_ids
        if (degree := max(degrees.get(entity_id, 0), 0))
    ) / len(entity_ids)
    quality = min(max(float(record["quality"]), 0.0), 1.0)
    return 0.75 * connectivity + 0.25 * quality


def _hidden_path_stable_id(record: dict[str, Any]) -> str:
    return "|".join(str(value) for value in record["claimIds"])


def _json_properties(value: object) -> JsonObject:
    if not isinstance(value, str):
        return {}
    try:
        parsed = json.loads(value)
    except json.JSONDecodeError:
        return {}
    return parsed if isinstance(parsed, dict) else {}


def _normalized_name(value: str) -> str:
    return " ".join(value.casefold().split())


def _jaro_winkler(left: str, right: str) -> float:
    """Dependency-free Jaro-Winkler normalized similarity used only after ANN fallback."""
    if left == right:
        return 1.0
    if not left or not right:
        return 0.0
    distance = max(len(left), len(right)) // 2 - 1
    left_matches = [False] * len(left)
    right_matches = [False] * len(right)
    matches = 0
    for left_index, character in enumerate(left):
        start = max(0, left_index - distance)
        end = min(left_index + distance + 1, len(right))
        for right_index in range(start, end):
            if right_matches[right_index] or character != right[right_index]:
                continue
            left_matches[left_index] = True
            right_matches[right_index] = True
            matches += 1
            break
    if matches == 0:
        return 0.0
    left_order = [left[index] for index, matched in enumerate(left_matches) if matched]
    right_order = [right[index] for index, matched in enumerate(right_matches) if matched]
    transpositions = sum(a != b for a, b in zip(left_order, right_order, strict=True)) / 2
    jaro = (matches / len(left) + matches / len(right) + (matches - transpositions) / matches) / 3
    prefix = 0
    for a, b in zip(left[:4], right[:4], strict=False):
        if a != b:
            break
        prefix += 1
    return jaro + prefix * 0.1 * (1.0 - jaro)
