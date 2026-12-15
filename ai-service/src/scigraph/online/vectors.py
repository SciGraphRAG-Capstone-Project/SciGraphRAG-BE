"""VectorStore (spec 02 Q1.4): KG vectors read from the artifacts, ANN in memory or by Neo4j.

Every cosine returned is recomputed as a dot product of the RAM vectors, also when Neo4j runs the
ANN, so both backends give the same numbers (Neo4j's cosine score lies in [0, 1] and is not used).
"""

from __future__ import annotations

from collections.abc import Sequence
from typing import Any, Protocol

import numpy as np

KINDS: tuple[str, ...] = ("entity_name", "entity_profile", "triple_context", "chunk_text")
INDEX_OF = {  # index names of the KG build spec (K9.3)
    "entity_name": "entity_name_vector",
    "entity_profile": "entity_profile_vector",
    "triple_context": "triple_context_embedding_vector",
    "chunk_text": "chunk_embedding_vector",
}
ID_PROPERTY = {
    "entity_name": "entity_id",
    "entity_profile": "entity_id",
    "triple_context": "claim_id",
    "chunk_text": "chunk_id",
}


class QueryEncoder(Protocol):
    """Embeds one query text at question time (Q5.0 question, Q4 mentions, Q5 search texts)."""

    def encode(self, text: str, instruction: str | None = None) -> Any: ...


class BGEQueryEncoder:
    """BGE with the instruction prepended to the text (BGE v1.5 usage); normalized vectors."""

    def __init__(self, inner: Any) -> None:
        self.inner = inner  # scigraph.embed.encoder.Encoder (CachedEncoder of BGEEncoder)
        self.calls: list[tuple[str, str | None]] = []

    def encode(self, text: str, instruction: str | None = None) -> np.ndarray:
        self.calls.append((text, instruction))
        return self.inner.encode([(instruction or "") + text])[0]


class Neo4jGateway(Protocol):
    def import_runs(self) -> list[tuple[str, str | None]]: ...

    def vector_index_states(self) -> dict[str, str]: ...

    def counts(self) -> dict[str, int]: ...

    def query_nodes(self, index: str, k: int, vector: list[float]) -> list[str]: ...


class StoreGateway:
    """Neo4jGateway over scigraph.graph.neo4j_store.Neo4jStore."""

    def __init__(self, store: Any) -> None:
        self.store = store

    def import_runs(self) -> list[tuple[str, str | None]]:
        rows = self.store.run("MATCH (r:ImportRun) RETURN r.run_id AS id, r.artifact_sha256 AS sha")
        return sorted((row["id"], row["sha"]) for row in rows)

    def vector_index_states(self) -> dict[str, str]:
        rows = self.store.run("SHOW VECTOR INDEXES YIELD name, state RETURN name, state")
        return {row["name"]: row["state"] for row in rows}

    def counts(self) -> dict[str, int]:
        def one(query: str) -> int:
            return int(self.store.run(query)[0]["n"])

        return {
            "entities": one("MATCH (n:Entity) RETURN count(n) AS n"),
            "claims": one("MATCH (n:Claim) RETURN count(n) AS n"),
            "chunks": one("MATCH (n:Chunk) RETURN count(n) AS n"),
            "claim_links": one("MATCH ()-[r:CLAIM_LINK]->() RETURN count(r) AS n"),
            "synonym_edges": one("MATCH ()-[r:SYNONYM_OF]->() RETURN count(r) AS n"),
        }

    def query_nodes(self, index: str, k: int, vector: list[float]) -> list[str]:
        kind = next(k for k, name in INDEX_OF.items() if name == index)
        prop = ID_PROPERTY[kind]
        rows = self.store.run(
            "CALL db.index.vector.queryNodes($index, $k, $q) YIELD node, score "
            f"RETURN node.{prop} AS id",
            index=index,
            k=int(k),
            q=vector,
        )
        return [row["id"] for row in rows]


class VectorStore:
    def __init__(
        self,
        tables: dict[str, tuple[list[str], np.ndarray]],
        *,
        backend: str = "memory",
        gateway: Neo4jGateway | None = None,
    ) -> None:
        if backend == "neo4j" and gateway is None:
            raise ValueError("vector_backend neo4j needs a Neo4j gateway")
        self.backend = backend
        self.gateway = gateway
        self.ids: dict[str, list[str]] = {}
        self.matrix: dict[str, np.ndarray] = {}
        self.row: dict[str, dict[str, int]] = {}
        for kind, (owner_ids, matrix) in tables.items():
            order = sorted(range(len(owner_ids)), key=lambda i: owner_ids[i])
            self.ids[kind] = [owner_ids[i] for i in order]
            self.matrix[kind] = np.asarray(matrix, dtype=np.float32)[order]
            self.row[kind] = {owner: i for i, owner in enumerate(self.ids[kind])}

    def has(self, kind: str, owner_id: str) -> bool:
        return owner_id in self.row.get(kind, {})

    def vec(self, kind: str, owner_id: str) -> np.ndarray:
        return self.matrix[kind][self.row[kind][owner_id]]

    def cos(self, kind: str, q: Any, owner_ids: Sequence[str]) -> np.ndarray:
        if not owner_ids:
            return np.zeros(0, dtype=np.float32)
        rows = [self.row[kind][o] for o in owner_ids]
        return self.matrix[kind][rows] @ np.asarray(q, dtype=np.float32)

    def ann(self, kind: str, q: Any, k: int) -> list[tuple[str, float]]:
        if kind not in self.matrix or k <= 0:
            return []
        if self.backend == "neo4j":
            assert self.gateway is not None
            vector = np.asarray(q, dtype=np.float32).astype(float).tolist()
            found = [i for i in self.gateway.query_nodes(INDEX_OF[kind], k, vector)]
            candidates = sorted({i for i in found if self.has(kind, i)})
        else:
            scores = self.matrix[kind] @ np.asarray(q, dtype=np.float32)
            take = min(k, len(scores))
            order = np.argsort(-scores, kind="stable")[:take]  # rows are sorted by ID: ties by ID
            candidates = [self.ids[kind][i] for i in order]
        recomputed = self.cos(kind, q, candidates)
        pairs = [(c, float(s)) for c, s in zip(candidates, recomputed, strict=True)]
        pairs.sort(key=lambda item: (-item[1], item[0]))
        return pairs[:k]


def tables_from_artifacts(artifacts: list[Any]) -> dict[str, tuple[list[str], np.ndarray]]:
    """Active vectors per kind; the caller has checked there is exactly one per owner."""
    rows: dict[str, dict[str, np.ndarray]] = {kind: {} for kind in KINDS}
    for artifact in artifacts:
        for record, row in zip(artifact.embeddings, artifact.embedding_rows, strict=True):
            if record.status == "STALE" or row is None or record.kind not in rows:
                continue
            rows[record.kind].setdefault(record.owner_id, artifact.vectors[row])
    tables = {}
    for kind, by_owner in rows.items():
        owners = sorted(by_owner)
        dimension = next(iter(by_owner.values())).shape[0] if by_owner else 0
        matrix = (
            np.stack([by_owner[o] for o in owners]).astype(np.float32)
            if owners
            else np.zeros((0, dimension), dtype=np.float32)
        )
        tables[kind] = (owners, matrix)
    return tables
