"""Bounded, resumable import of one validated build-scoped graph package."""

import json
from typing import Any

from neo4j import Driver, GraphDatabase, Result, Session

from scigraphrag.pipeline.graph.build import BuildGraphPackage


class GraphImportConflictError(RuntimeError):
    """A build identity already exists with different immutable lineage."""


_BATCH_SIZE = 64


class _BatchedWriter:
    """Commit each bounded UNWIND batch; IMPORTING remains invisible until the final gate."""

    def __init__(self, session: Session) -> None:
        self._session = session

    def run(self, query: str, **parameters: Any) -> Result:
        row_keys = [
            key
            for key in ("entities", "mentions", "synonyms", "evidence", "claims", "embeddings")
            if key in parameters
        ]
        if not row_keys:
            return self._session.run(query, **parameters)
        key = row_keys[0]
        rows = parameters[key]
        if not isinstance(rows, list):
            raise TypeError("graph import rows must be a list")
        result: Result | None = None
        for offset in range(0, len(rows), _BATCH_SIZE):
            if result is not None:
                result.consume()
            result = self._session.run(
                query, **{**parameters, key: rows[offset : offset + _BATCH_SIZE]}
            )
        return result if result is not None else self._session.run(query, **parameters)


class Neo4jGraphImporter:
    def __init__(self, driver: Driver, database: str, *, embedding_dimensions: int) -> None:
        self._driver = driver
        self._database = database
        self._dimensions = embedding_dimensions

    @classmethod
    def connect(
        cls,
        uri: str,
        username: str,
        password: str,
        database: str,
        *,
        embedding_dimensions: int,
    ) -> "Neo4jGraphImporter":
        return cls(
            GraphDatabase.driver(uri, auth=(username, password)),
            database,
            embedding_dimensions=embedding_dimensions,
        )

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
            "CREATE CONSTRAINT triple_embedding_scope IF NOT EXISTS "
            "FOR (n:TripleContextEmbedding) REQUIRE "
            "(n.projectId, n.buildId, n.embeddingId) IS UNIQUE",
            "CREATE CONSTRAINT graph_aux_embedding_scope IF NOT EXISTS "
            "FOR (n:GraphAuxEmbedding) REQUIRE "
            "(n.projectId, n.buildId, n.embeddingId) IS UNIQUE",
            "CREATE VECTOR INDEX triple_context_embedding IF NOT EXISTS "
            "FOR (n:TripleContextEmbedding) ON n.vector OPTIONS {indexConfig: {"
            f"`vector.dimensions`: {self._dimensions}, `vector.similarity_function`: 'cosine'"
            "}}",
            "CREATE VECTOR INDEX graph_aux_embedding IF NOT EXISTS "
            "FOR (n:GraphAuxEmbedding) ON n.vector OPTIONS {indexConfig: {"
            f"`vector.dimensions`: {self._dimensions}, `vector.similarity_function`: 'cosine'"
            "}}",
        )
        with self._driver.session(database=self._database) as session:
            for statement in statements:
                session.run(statement).consume()

    def import_package(self, package: BuildGraphPackage) -> bool:
        with self._driver.session(database=self._database) as session:
            return self._import(_BatchedWriter(session), package)

    @staticmethod
    def _import(tx: _BatchedWriter, package: BuildGraphPackage) -> bool:
        scope: dict[str, Any] = {
            "projectId": str(package.project_id),
            "buildId": str(package.build_id),
        }
        prior = tx.run(
            "MATCH (build:GraphBuild {projectId: $projectId, buildId: $buildId}) "
            "RETURN properties(build)['manifestHash'] AS manifestHash, build.status AS status",
            **scope,
        ).single()
        if prior is not None:
            if prior["manifestHash"] != package.manifest_hash:
                raise GraphImportConflictError(
                    "buildId was reused with a different immutable manifest"
                )
            if prior["status"] in {"READY", "ACTIVE"}:
                return False
            if prior["status"] != "IMPORTING":
                raise GraphImportConflictError("build import exists in an unexpected state")
        else:
            tx.run(
                "CREATE (build:GraphBuild {projectId: $projectId, buildId: $buildId, "
                "manifestHash: $manifestHash, pipelineConfigId: $pipelineConfigId, "
                "status: 'IMPORTING', active: false, createdAt: datetime()})",
                **scope,
                manifestHash=package.manifest_hash,
                pipelineConfigId=package.pipeline_config_id,
            ).consume()
        tx.run(
            """
            UNWIND $entities AS item
            MATCH (build:GraphBuild {projectId: $projectId, buildId: $buildId})
            MERGE (entity:Entity {projectId: $projectId, buildId: $buildId,
                   entityId: item.entityId})
            SET entity.canonicalName = item.canonicalName, entity.entityType = item.entityType,
                entity.aliases = item.aliases, entity.status = 'ACTIVE', entity.active = true
            MERGE (entity)-[:RECORDED_IN]->(build)
            """,
            **scope,
            entities=[
                {
                    "entityId": str(item.entity_id),
                    "canonicalName": item.canonical_name,
                    "entityType": item.entity_type,
                    "aliases": list(item.aliases),
                }
                for item in package.entities
            ],
        ).consume()
        tx.run(
            """
            UNWIND $mentions AS item
            MATCH (build:GraphBuild {projectId: $projectId, buildId: $buildId}),
                  (entity:Entity {projectId: $projectId, buildId: $buildId,
                   entityId: item.entityId})
            MERGE (evidence:Evidence {projectId: $projectId, buildId: $buildId,
                   evidenceId: item.evidenceId})
            SET evidence.paperId = item.paperId,
                evidence.processingVersionId = item.processingVersionId,
                evidence.chunkId = item.chunkId, evidence.text = item.text,
                evidence.checksum = item.checksum, evidence.page = item.page,
                evidence.section = item.section, evidence.startOffset = item.startOffset,
                evidence.endOffset = item.endOffset, evidence.evidenceKind = 'ENTITY_MENTION'
            MERGE (entity)-[:MENTIONED_IN]->(evidence)
            MERGE (evidence)-[:RECORDED_IN]->(build)
            SET entity.paperMentions = reduce(
                papers = coalesce(entity.paperMentions, []), paperId IN [item.paperId] |
                CASE WHEN paperId IN papers THEN papers ELSE papers + paperId END)
            """,
            **scope,
            mentions=[
                {
                    "entityId": str(item.entity_id),
                    "evidenceId": str(item.evidence.evidence_id),
                    "paperId": str(item.evidence.paper_id),
                    "processingVersionId": str(item.evidence.processing_version_id),
                    "chunkId": item.evidence.chunk_id,
                    "text": item.evidence.text,
                    "checksum": item.evidence.checksum,
                    "page": item.evidence.page,
                    "section": item.evidence.section,
                    "startOffset": item.evidence.start_offset,
                    "endOffset": item.evidence.end_offset,
                }
                for item in package.entity_mentions
            ],
        ).consume()
        tx.run(
            """
            UNWIND $synonyms AS item
            MATCH (a:Entity {projectId: $projectId, buildId: $buildId,
                   entityId: item.entityIdA}),
                  (b:Entity {projectId: $projectId, buildId: $buildId,
                   entityId: item.entityIdB})
            MERGE (a)-[edge:SYNONYM_OF {projectId: $projectId, buildId: $buildId,
                   synonymId: item.synonymId}]->(b)
            SET edge.weight = item.weight
            """,
            **scope,
            synonyms=[
                {
                    "synonymId": str(item.synonym_id),
                    "entityIdA": str(item.entity_id_a),
                    "entityIdB": str(item.entity_id_b),
                    "weight": item.weight,
                }
                for item in package.synonym_edges
            ],
        ).consume()
        tx.run(
            """
            UNWIND $evidence AS item
            MATCH (build:GraphBuild {projectId: $projectId, buildId: $buildId})
            MERGE (evidence:Evidence {projectId: $projectId, buildId: $buildId,
                   evidenceId: item.evidenceId})
            SET evidence.paperId = item.paperId,
                evidence.processingVersionId = item.processingVersionId,
                evidence.chunkId = item.chunkId, evidence.text = item.text,
                evidence.checksum = item.checksum, evidence.page = item.page,
                evidence.section = item.section, evidence.startOffset = item.startOffset,
                evidence.endOffset = item.endOffset
            MERGE (evidence)-[:RECORDED_IN]->(build)
            """,
            **scope,
            evidence=[
                {
                    "evidenceId": str(item.evidence_id),
                    "paperId": str(item.paper_id),
                    "processingVersionId": str(item.processing_version_id),
                    "chunkId": item.chunk_id,
                    "text": item.text,
                    "checksum": item.checksum,
                    "page": item.page,
                    "section": item.section,
                    "startOffset": item.start_offset,
                    "endOffset": item.end_offset,
                }
                for item in package.evidence
            ],
        ).consume()
        tx.run(
            """
            UNWIND $claims AS item
            MATCH (build:GraphBuild {projectId: $projectId, buildId: $buildId}),
                  (subject:Entity {projectId: $projectId, buildId: $buildId,
                   entityId: item.subjectEntityId}),
                  (object:Entity {projectId: $projectId, buildId: $buildId,
                   entityId: item.objectEntityId}),
                  (evidence:Evidence {projectId: $projectId, buildId: $buildId,
                   evidenceId: item.evidenceId})
            MERGE (claim:Claim {projectId: $projectId, buildId: $buildId,
                   claimId: item.claimId})
            SET claim.subjectEntityId = item.subjectEntityId,
                claim.objectEntityId = item.objectEntityId, claim.predicate = item.predicate,
                claim.polarity = item.polarity, claim.modality = item.modality,
                claim.qualifiersJson = item.qualifiersJson, claim.context = item.context,
                claim.quality = item.quality, claim.status = item.status,
                claim.valid = item.valid, claim.active = item.active,
                claim.predicateKey = item.predicateKey,
                claim.evidenceCount = size(item.evidenceIds), claim.evidenceIds = item.evidenceIds
            MERGE (subject)-[:SUBJECT_OF]->(claim)
            MERGE (object)-[:OBJECT_OF]->(claim)
            MERGE (claim)-[:SUPPORTED_BY]->(evidence)
            MERGE (claim)-[:RECORDED_IN]->(build)
            FOREACH (_ IN CASE WHEN item.status = 'ACCEPTED' AND item.valid AND item.active
                         THEN [1] ELSE [] END |
                MERGE (subject)-[link:CLAIM_LINK {projectId: $projectId, buildId: $buildId,
                       claimId: item.claimId}]->(object)
                ON CREATE SET link.resourceFlow = 0.0
                SET link.sourceEntityId = item.subjectEntityId,
                    link.targetEntityId = item.objectEntityId, link.predicate = item.predicate,
                    link.polarity = item.polarity, link.modality = item.modality,
                    link.quality = item.quality, link.status = item.status,
                    link.valid = item.valid, link.active = item.active,
                    link.evidenceCount = size(item.evidenceIds)
            )
            """,
            **scope,
            claims=[
                {
                    "claimId": str(item.claim_id),
                    "subjectEntityId": str(item.subject_entity_id),
                    "objectEntityId": str(item.object_entity_id),
                    "predicate": item.predicate,
                    "polarity": item.polarity,
                    "modality": item.modality,
                    "qualifiersJson": json.dumps(
                        item.qualifiers,
                        ensure_ascii=False,
                        separators=(",", ":"),
                        sort_keys=True,
                    ),
                    "context": item.context,
                    "quality": item.quality,
                    "status": item.status,
                    "valid": item.valid,
                    "active": item.active,
                    "evidenceId": str(item.evidence_id),
                    "evidenceIds": [
                        str(value) for value in (item.evidence_ids or (item.evidence_id,))
                    ],
                    "predicateKey": item.predicate_key,
                }
                for item in package.claims
            ],
        ).consume()
        tx.run(
            """
            UNWIND $claims AS item
            MATCH (claim:Claim {projectId: $projectId, buildId: $buildId,
                  claimId: item.claimId})
            UNWIND item.additionalEvidenceIds AS evidenceId
            MATCH (evidence:Evidence {projectId: $projectId, buildId: $buildId,
                  evidenceId: evidenceId})
            MERGE (claim)-[:SUPPORTED_BY]->(evidence)
            """,
            **scope,
            claims=[
                {
                    "claimId": str(item.claim_id),
                    "additionalEvidenceIds": [str(value) for value in item.evidence_ids[1:]],
                }
                for item in package.claims
            ],
        ).consume()
        tx.run(
            """
            UNWIND $embeddings AS item
            MATCH (build:GraphBuild {projectId: $projectId, buildId: $buildId}),
                  (claim:Claim {projectId: $projectId, buildId: $buildId,
                   claimId: item.claimId})
            MERGE (embedding:TripleContextEmbedding {projectId: $projectId,
                   buildId: $buildId, embeddingId: item.embeddingId})
            SET embedding.claimId = item.claimId, embedding.inputHash = item.inputHash,
                embedding.inputText = item.inputText, embedding.vector = item.vector,
                embedding.representation = 'TRIPLE_CONTEXT',
                embedding.provider = $embeddingProvider, embedding.model = $embeddingModel,
                embedding.revision = $embeddingRevision,
                embedding.dimension = size(item.vector), embedding.normalized = true,
                embedding.metric = 'cosine', embedding.stale = false
            MERGE (embedding)-[:EMBEDS_CLAIM]->(claim)
            MERGE (embedding)-[:RECORDED_IN]->(build)
            """,
            **scope,
            embeddingProvider=package.model_pins["embedding.provider"],
            embeddingModel=package.model_pins["embedding.model"],
            embeddingRevision=package.model_pins["embedding.revision"],
            embeddings=[
                {
                    "embeddingId": str(item.embedding_id),
                    "claimId": str(item.claim_id),
                    "inputHash": item.input_hash,
                    "inputText": item.text,
                    "vector": list(item.vector),
                }
                for item in package.embeddings
            ],
        ).consume()
        tx.run(
            """
            UNWIND $embeddings AS item
            MATCH (build:GraphBuild {projectId: $projectId, buildId: $buildId})
            MERGE (embedding:GraphAuxEmbedding {projectId: $projectId,
                   buildId: $buildId, embeddingId: item.embeddingId})
            SET embedding.ownerId = item.ownerId, embedding.kind = item.kind,
                embedding.representationVersion = item.representationVersion,
                embedding.inputHash = item.inputHash, embedding.inputText = item.inputText,
                embedding.vector = item.vector, embedding.provider = $embeddingProvider,
                embedding.model = $embeddingModel, embedding.revision = $embeddingRevision,
                embedding.dimension = size(item.vector), embedding.normalized = true,
                embedding.metric = 'cosine', embedding.stale = false
            MERGE (embedding)-[:RECORDED_IN]->(build)
            """,
            **scope,
            embeddingProvider=package.model_pins["embedding.provider"],
            embeddingModel=package.model_pins["embedding.model"],
            embeddingRevision=package.model_pins["embedding.revision"],
            embeddings=[
                {
                    "embeddingId": str(item.embedding_id),
                    "ownerId": item.owner_id,
                    "kind": item.kind,
                    "representationVersion": item.representation_version,
                    "inputHash": item.input_hash,
                    "inputText": item.text,
                    "vector": list(item.vector),
                }
                for item in package.auxiliary_embeddings
            ],
        ).consume()
        counts = tx.run(
            """
            MATCH (build:GraphBuild {projectId: $projectId, buildId: $buildId})
            OPTIONAL MATCH (claim:Claim {projectId: $projectId, buildId: $buildId})
            WITH build, count(claim) AS claimCount
            OPTIONAL MATCH (embedding:TripleContextEmbedding {projectId: $projectId,
                           buildId: $buildId})
            WITH build, claimCount, count(embedding) AS embeddingCount
            RETURN claimCount, embeddingCount
            """,
            **scope,
        ).single(strict=True)
        eligible_count = sum(
            1
            for claim in package.claims
            if claim.status == "ACCEPTED" and claim.valid and claim.active
        )
        if int(counts["embeddingCount"]) != eligible_count:
            raise RuntimeError("persistent Triple Context vector completeness gate failed")
        if package.pipeline_config_id.startswith("scigraph-v2-"):
            expected = 2 * len(package.entities) + len(
                {
                    item.owner_id
                    for item in package.auxiliary_embeddings
                    if item.kind == "CHUNK_TEXT"
                }
            )
            auxiliary_count = tx.run(
                "MATCH (embedding:GraphAuxEmbedding {projectId: $projectId, "
                "buildId: $buildId}) RETURN count(embedding) AS count",
                **scope,
            ).single(strict=True)["count"]
            if len(package.auxiliary_embeddings) != expected or int(auxiliary_count) != expected:
                raise RuntimeError("persistent SciGraph auxiliary vector completeness gate failed")
        tx.run(
            "MATCH (build:GraphBuild {projectId: $projectId, buildId: $buildId}) "
            "SET build.status = 'READY', build.readyAt = datetime(), "
            "build.claimCount = $claimCount, build.embeddingCount = $embeddingCount",
            **scope,
            claimCount=int(counts["claimCount"]),
            embeddingCount=int(counts["embeddingCount"]),
        ).consume()
        return True
