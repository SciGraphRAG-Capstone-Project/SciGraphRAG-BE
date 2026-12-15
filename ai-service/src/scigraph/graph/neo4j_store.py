"""K8.3: Neo4j import (nodes, edges), vectors and vector indexes, post-import checks.

Rewritten for the schemaless model; the TuanHV ``graph/neo4j_repository.py`` and
``workflows/neo4j_import.py`` served only as reference (parameterized writes, .env reading).
"""

from __future__ import annotations

import importlib
import os
from collections.abc import Iterable
from datetime import UTC, datetime
from pathlib import Path
from typing import Any

from scigraph.config import Neo4jSection
from scigraph.io.artifact import Artifact

CONSTRAINTS = (
    "CREATE CONSTRAINT source_id IF NOT EXISTS FOR (n:Source) REQUIRE n.source_id IS UNIQUE",
    "CREATE CONSTRAINT chunk_id IF NOT EXISTS FOR (n:Chunk) REQUIRE n.chunk_id IS UNIQUE",
    "CREATE CONSTRAINT mention_id IF NOT EXISTS FOR (n:Mention) REQUIRE n.mention_id IS UNIQUE",
    "CREATE CONSTRAINT entity_id IF NOT EXISTS FOR (n:Entity) REQUIRE n.entity_id IS UNIQUE",
    "CREATE CONSTRAINT claim_id IF NOT EXISTS FOR (n:Claim) REQUIRE n.claim_id IS UNIQUE",
    "CREATE CONSTRAINT evidence_id IF NOT EXISTS FOR (n:Evidence) REQUIRE n.evidence_id IS UNIQUE",
    # Not in the spec list: import runs are nodes too (D-K9-2).
    "CREATE CONSTRAINT import_run_id IF NOT EXISTS FOR (n:ImportRun) REQUIRE n.run_id IS UNIQUE",
)

NODE_QUERIES: dict[str, str] = {
    "Source": """UNWIND $rows AS row MERGE (n:Source {source_id: row.source_id})
        SET n.title = row.title, n.text = row.text, n.dataset = row.dataset""",
    "Chunk": """UNWIND $rows AS row MERGE (n:Chunk {chunk_id: row.chunk_id})
        SET n.start = row.start, n.end = row.end, n.text = row.text,
            n.chunker_version = row.chunker_version
        WITH n, row MATCH (s:Source {source_id: row.source_id}) MERGE (n)-[:FROM_SOURCE]->(s)""",
    "Mention": """UNWIND $rows AS row MERGE (n:Mention {mention_id: row.mention_id})
        SET n.surface_form = row.surface_form, n.start = row.start, n.end = row.end,
            n.is_value = row.is_value, n.kind = row.kind
        WITH n, row UNWIND row.chunk_ids AS cid MATCH (c:Chunk {chunk_id: cid})
        MERGE (n)-[:IN_CHUNK]->(c)""",
    "Entity": """UNWIND $rows AS row MERGE (n:Entity {entity_id: row.entity_id})
        SET n.canonical_name = row.canonical_name, n.name_key = row.name_key,
            n.aliases = row.aliases, n.is_value = row.is_value,
            n.normalized_value = row.normalized_value, n.profile_text = row.profile_text,
            n.name_text = row.name_text
        WITH n, row UNWIND row.member_ids AS mid
        MATCH (m:Mention {mention_id: mid}) MERGE (m)-[:REFERS_TO]->(n)""",
    "Evidence": """UNWIND $rows AS row MERGE (n:Evidence {evidence_id: row.evidence_id})
        SET n.start = row.start, n.end = row.end, n.text = row.text
        WITH n, row MATCH (s:Source {source_id: row.source_id}) MERGE (n)-[:IN_SOURCE]->(s)""",
    "Claim": """UNWIND $rows AS row MERGE (n:Claim {claim_id: row.claim_id})
        SET n.predicate = row.predicate, n.predicates = row.predicates,
            n.predicate_key = row.predicate_key, n.llm_quotes = row.llm_quotes,
            n.resolved_from = row.resolved_from, n.context_text = row.context_text
        WITH n, row
        MATCH (s:Entity {entity_id: row.subject_entity_id}),
              (o:Entity {entity_id: row.object_entity_id})
        MERGE (n)-[:SUBJECT]->(s) MERGE (n)-[:OBJECT]->(o)
        MERGE (s)-[l:CLAIM_LINK {claim_id: row.claim_id}]->(o)
        SET l.predicate = row.predicate, l.predicate_key = row.predicate_key
        WITH n, row UNWIND row.evidence_ids AS eid
        MATCH (e:Evidence {evidence_id: eid}) MERGE (n)-[:SUPPORTED_BY]->(e)""",
    "SynonymEdge": """UNWIND $rows AS row
        MATCH (a:Entity {entity_id: row.entity_id_a}), (b:Entity {entity_id: row.entity_id_b})
        MERGE (a)-[r:SYNONYM_OF {synonym_id: row.synonym_id}]->(b) SET r.weight = row.weight""",
}

# Names fixed by the spec (K8.3): the Online side uses them.
VECTOR_INDEXES = (
    ("entity_profile_vector", "Entity", "profile_vector"),
    ("entity_name_vector", "Entity", "name_vector"),
    ("triple_context_embedding_vector", "Claim", "context_vector"),
    ("chunk_embedding_vector", "Chunk", "text_vector"),
)
VECTOR_KINDS = (
    ("entity_profile", "entity_id"),
    ("entity_name", "entity_id"),
    ("triple_context", "claim_id"),
    ("chunk_text", "chunk_id"),
)


class Neo4jStoreError(Exception):
    pass


def read_env_file(path: Path) -> dict[str, str]:
    """Minimal KEY=VALUE reader (ported from TuanHV ``workflows/neo4j_import.py``)."""
    if not path.is_file():
        return {}
    values: dict[str, str] = {}
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        value = value.strip()
        if len(value) >= 2 and value[0] == value[-1] and value[0] in "\"'":
            value = value[1:-1]
        values[key.strip()] = value
    return values


def _batches(rows: list[dict[str, Any]], size: int) -> Iterable[list[dict[str, Any]]]:
    for start in range(0, len(rows), size):
        yield rows[start : start + size]


class Neo4jStore:
    def __init__(self, driver: Any, database: str, batch_size: int = 1000) -> None:
        self.driver = driver
        self.database = database
        self.batch_size = batch_size

    @classmethod
    def connect(
        cls,
        config: Neo4jSection,
        *,
        uri: str | None = None,
        database: str | None = None,
        env_file: Path = Path(".env"),
        create_database: bool = False,
    ) -> Neo4jStore:
        neo4j = importlib.import_module("neo4j")
        env = read_env_file(env_file)
        user = os.environ.get(config.user_env) or env.get(config.user_env)
        password = os.environ.get(config.password_env) or env.get(config.password_env)
        if not user or not password:
            raise Neo4jStoreError(
                f"set {config.user_env} and {config.password_env} in the environment or {env_file}"
            )
        driver = neo4j.GraphDatabase.driver(uri or config.uri, auth=(user, password))
        driver.verify_connectivity()
        name = database or config.database
        if create_database:
            driver.execute_query(f"CREATE DATABASE `{name}` IF NOT EXISTS WAIT", database_="system")
        return cls(driver, name, config.batch_size)

    def close(self) -> None:
        self.driver.close()

    def run(self, query: str, **params: Any) -> list[dict[str, Any]]:
        records, _, _ = self.driver.execute_query(query, params, database_=self.database)
        return [record.data() for record in records]

    def _write_batches(self, query: str, rows: list[dict[str, Any]]) -> None:
        with self.driver.session(database=self.database) as session:
            for batch in _batches(rows, self.batch_size):
                session.execute_write(lambda tx, b=batch: tx.run(query, rows=b).consume())

    # --- import --------------------------------------------------------------------------
    def foreign_content(self, run_id: str) -> tuple[list[str], int]:
        others = self.run(
            "MATCH (r:ImportRun) WHERE r.run_id <> $run_id RETURN r.run_id AS id", run_id=run_id
        )
        own = self.run("MATCH (r:ImportRun {run_id: $run_id}) RETURN count(r) AS n", run_id=run_id)
        nodes = self.run("MATCH (n) RETURN count(n) AS n")[0]["n"]
        unknown = nodes if (not others and not own[0]["n"]) else 0
        return [row["id"] for row in others], unknown

    def import_artifact(self, artifact: Artifact, *, allow_mixed: bool = False) -> dict[str, Any]:
        run_id = artifact.graph["run_id"]
        others, unknown = self.foreign_content(run_id)
        if (others or unknown) and not allow_mixed:
            raise Neo4jStoreError(
                f"database {self.database!r} is not empty: other runs {others or '-'}, "
                f"{unknown} nodes without an ImportRun; use an empty database or --allow-mixed"
            )
        for statement in CONSTRAINTS:
            self.run(statement)
        texts = artifact.active_texts()
        mention_rows = [
            {**m.model_dump(), "kind": "value" if m.is_value else "name"} for m in artifact.mentions
        ]
        rows: dict[str, list[dict[str, Any]]] = {
            "Source": [s.model_dump() for s in artifact.sources],
            "Chunk": [c.model_dump() for c in artifact.chunks],
            "Mention": mention_rows,
            "Entity": [
                {
                    **e.model_dump(),
                    "member_ids": list(e.mention_ids),
                    "profile_text": texts.get((e.entity_id, "entity_profile")),
                    "name_text": texts.get((e.entity_id, "entity_name")),
                }
                for e in artifact.entities
            ],
            "Evidence": [e.model_dump() for e in artifact.evidence],
            "Claim": [
                {**c.model_dump(), "context_text": texts.get((c.claim_id, "triple_context"))}
                for c in artifact.claims
            ],
            "SynonymEdge": [e.model_dump() for e in artifact.synonym_edges],
        }
        for label, query in NODE_QUERIES.items():
            self._write_batches(query, rows[label])
        self.run(
            """MERGE (r:ImportRun {run_id: $run_id})
               SET r.config_hash = $config_hash, r.artifact_sha256 = $sha, r.imported_at = $at""",
            run_id=run_id,
            config_hash=artifact.graph["config_hash"],
            sha=artifact.sha256,
            at=datetime.now(UTC).isoformat(),
        )
        return {label: len(values) for label, values in rows.items()}

    def write_vectors(self, artifact: Artifact) -> dict[str, int]:
        written: dict[str, int] = {}
        for (_, label, prop), (kind, key) in zip(VECTOR_INDEXES, VECTOR_KINDS, strict=True):
            rows = [
                {"id": record.owner_id, "vector": artifact.vectors[row].astype(float).tolist()}
                for record, row in zip(artifact.embeddings, artifact.embedding_rows, strict=True)
                if record.kind == kind and row is not None
            ]
            query = (
                f"UNWIND $rows AS row MATCH (n:{label} {{{key}: row.id}}) SET n.{prop} = row.vector"
            )
            self._write_batches(query, rows)
            written[f"{label}.{prop}"] = len(rows)
        return written

    def create_vector_indexes(self, dimension: int) -> None:
        for name, label, prop in VECTOR_INDEXES:
            self.run(
                f"CREATE VECTOR INDEX {name} IF NOT EXISTS FOR (n:{label}) ON (n.{prop}) "
                f"OPTIONS {{indexConfig: {{`vector.dimensions`: {int(dimension)}, "
                f"`vector.similarity_function`: 'cosine'}}}}"
            )
        self.run("CALL db.awaitIndexes(600)")

    # --- checks ------------------------------------------------------------------------------
    def verify_import(self, artifact: Artifact) -> list[str]:
        counts = artifact.summaries["counts"]
        expected_nodes = {
            "Source": counts["sources"],
            "Chunk": counts["chunks"],
            "Mention": counts["mentions"],
            "Entity": counts["entities"],
            "Claim": counts["claims"],
            "Evidence": counts["evidence"],
        }
        expected_edges = {"CLAIM_LINK": counts["claims"], "SYNONYM_OF": counts["synonym_edges"]}
        problems: list[str] = []
        for label, expected in expected_nodes.items():
            actual = self.run(f"MATCH (n:{label}) RETURN count(n) AS n")[0]["n"]
            if actual != expected:
                problems.append(f"{label}: {actual} nodes in Neo4j, {expected} in artifact")
        for rel, expected in expected_edges.items():
            actual = self.run(f"MATCH ()-[r:{rel}]->() RETURN count(r) AS n")[0]["n"]
            if actual != expected:
                problems.append(f"{rel}: {actual} edges in Neo4j, {expected} in artifact")
        return problems

    def verify_vectors(self) -> list[str]:
        problems = []
        for _, label, prop in VECTOR_INDEXES:
            missing = self.run(f"MATCH (n:{label}) WHERE n.{prop} IS NULL RETURN count(n) AS n")[0][
                "n"
            ]
            if missing:
                problems.append(f"{missing} {label} nodes without {prop}")
        names = {row["name"] for row in self.run("SHOW VECTOR INDEXES YIELD name RETURN name")}
        for name, _, _ in VECTOR_INDEXES:
            if name not in names:
                problems.append(f"vector index {name} missing")
        return problems
