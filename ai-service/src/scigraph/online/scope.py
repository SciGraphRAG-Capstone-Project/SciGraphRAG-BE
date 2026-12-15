"""Q1: KG scope, hash checks, loading the graph into RAM, vector and chunk checks (spec 02 Q1).

Runs once per run, never reads a question and never calls the LLM. Any failure stops the run.
"""

from __future__ import annotations

import hashlib
import statistics
import time
from collections import Counter
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

import numpy as np

from scigraph.embed.representations import REPRESENTATION_VERSIONS, chunk_version
from scigraph.io.artifact import (
    FORBIDDEN_FIELDS,
    Artifact,
    ArtifactInvalid,
    load_artifact,
    validate_artifact,
)
from scigraph.online.config import OnlineConfig, OnlineStop
from scigraph.online.kg_memory import KGMemory, build_kg_memory
from scigraph.online.trace import percentile
from scigraph.online.vectors import (
    INDEX_OF,
    KINDS,
    Neo4jGateway,
    VectorStore,
    tables_from_artifacts,
)

NORM_TOLERANCE = 1e-3
REBUILD_HINT = "dựng lại KG theo spec 19/11/2026"


@dataclass
class Scope:
    kg_scope_id: str
    kg: KGMemory
    vectors: VectorStore
    artifacts: list[Artifact]
    report: dict[str, Any] = field(default_factory=dict)

    @property
    def run_ids(self) -> list[str]:
        return [a.graph["run_id"] for a in self.artifacts]


def kg_scope_id(run_ids: list[str]) -> str:
    joined = "\x1f".join(sorted(run_ids))
    return "SCOPE_" + hashlib.sha256(joined.encode("utf-8")).hexdigest()[:12]


def _model_tag(config: OnlineConfig) -> str:
    return f"model={config.embedding.model.split('/')[-1]}, rev={config.embedding.revision[:8]}"


def artifact_chunk_mode(artifact: Artifact) -> str:
    vectors = (artifact.run_config.get("config") or {}).get("vectors") or {}
    return vectors.get("chunk_embed_mode") or "truncate"


def expected_versions(mode: str) -> dict[str, str]:
    return {**REPRESENTATION_VERSIONS, "chunk_text": chunk_version(mode)}


def load_artifacts(config: OnlineConfig) -> list[Artifact]:
    """Read every artifact; an artifact written before 19/11/2026 (fields removed that day) stops
    the run with ARTIFACT_CONFLICT."""
    artifacts = []
    for directory in config.kg.artifact_dirs:
        try:
            artifact = load_artifact(Path(directory), validate=False)
        except ArtifactInvalid as exc:
            removed = [i for i in exc.issues if i.code == "V14" and "removed" in i.message]
            if removed:
                raise OnlineStop(
                    "ARTIFACT_CONFLICT",
                    f"artifact {directory} có trường đã bỏ ({removed[0].ref_id}) → {REBUILD_HINT}",
                ) from exc
            raise OnlineStop(
                "ARTIFACT_INVALID", f"{directory}: {'; '.join(map(str, exc.issues[:3]))}"
            ) from exc
        check_removed_fields(artifact)
        artifacts.append(artifact)
    return artifacts


def check_removed_fields(artifact: Artifact) -> None:
    for name in ("entities", "claims"):
        for row in artifact.graph.get(name, []):
            found = FORBIDDEN_FIELDS & set(row)
            if found:
                raise OnlineStop(
                    "ARTIFACT_CONFLICT",
                    f"artifact {artifact.directory}: {name} có trường {sorted(found)[0]} "
                    f"→ {REBUILD_HINT}",
                )


def check_hashes(artifacts: list[Artifact], gateway: Neo4jGateway) -> None:
    """Q1.1 (neo4j backend): ImportRun hash equals sha256(extracted_graph.json); no other run."""
    runs = dict(gateway.import_runs())
    wanted = {a.graph["run_id"] for a in artifacts}
    for a in artifacts:
        run_id = a.graph["run_id"]
        if run_id not in runs:
            raise OnlineStop(
                "KG_HASH_MISMATCH",
                f"Neo4j không có ImportRun của {run_id} → chạy import-neo4j cho {a.directory}",
            )
        if runs[run_id] != a.sha256:
            raise OnlineStop(
                "KG_HASH_MISMATCH",
                f"ImportRun {run_id} có artifact_sha256={str(runs[run_id])[:12]}…, artifact "
                f"{a.directory} có {a.sha256[:12]}… → import lại vào database rỗng",
            )
    extra = sorted(set(runs) - wanted)
    if extra:
        raise OnlineStop(
            "SCOPE_MIXED",
            f"database có ImportRun ngoài kg.artifact_dirs: {extra} → dùng database riêng",
        )


def check_vectors(config: OnlineConfig, artifacts: list[Artifact]) -> None:
    """Q1.5 checks that need only the artifacts (four kinds, versions, dimension, norm)."""
    tag = _model_tag(config)
    for a in artifacts:
        run_id = a.graph["run_id"]
        expected_dimension = int((a.run_config.get("encoder") or {}).get("dimension") or 768)
        versions = expected_versions(artifact_chunk_mode(a))
        active = [
            (record, row)
            for record, row in zip(a.embeddings, a.embedding_rows, strict=True)
            if record.status != "STALE" and record.kind in KINDS
        ]
        per_kind: dict[str, Counter] = {kind: Counter() for kind in KINDS}
        for record, row in active:
            if row is not None:
                per_kind[record.kind][record.owner_id] += 1
        owners = {
            "triple_context": ("Claim", [c.claim_id for c in a.claims]),
            "entity_name": ("Entity", [e.entity_id for e in a.entities]),
            "entity_profile": ("Entity", [e.entity_id for e in a.entities]),
            "chunk_text": ("Chunk", [c.chunk_id for c in a.chunks]),
        }
        for kind in ("triple_context", "entity_name", "entity_profile", "chunk_text"):
            label, ids = owners[kind]
            bad = [i for i in ids if per_kind[kind][i] != 1]
            if bad:
                raise OnlineStop(
                    "VECTOR_MISSING",
                    f"{len(bad)}/{len(ids)} {label} thiếu vector {kind} ({tag})\n"
                    f"→ chạy lại K8 cho artifact {run_id}",
                )
        for record, row in active:
            problem = None
            if (record.model, record.revision) != (
                config.embedding.model,
                config.embedding.revision,
            ):
                problem = f"model {record.model}@{record.revision[:8]}"
            elif versions.get(record.kind) != record.representation_version:
                problem = (
                    f"representation_version {record.representation_version} ({record.kind}), "
                    f"cần {versions.get(record.kind)}"
                )
            elif record.dimension != expected_dimension or (
                row is not None and a.vectors.shape[1] != expected_dimension
            ):
                problem = f"dimension {record.dimension}"
            elif row is not None:
                norm = float(np.linalg.norm(a.vectors[row]))
                if abs(norm - 1.0) > NORM_TOLERANCE:
                    problem = f"L2 norm {norm:.4f}"
            if problem:
                raise OnlineStop(
                    "VECTOR_INCOMPATIBLE",
                    f"Embedding {record.embedding_id} ({record.kind}, owner {record.owner_id}): "
                    f"{problem}; Online cần {tag}, dimension {expected_dimension}\n"
                    f"→ chạy lại K8 cho artifact {run_id}",
                )


def check_embedding_conflicts(artifacts: list[Artifact]) -> None:
    seen: dict[tuple[str, str], str] = {}
    for a in artifacts:
        for record in a.embeddings:
            if record.status == "STALE":
                continue
            key = (record.owner_id, record.kind)
            if seen.setdefault(key, record.embedding_id) != record.embedding_id:
                raise OnlineStop(
                    "ARTIFACT_CONFLICT",
                    f"{record.kind} của {record.owner_id} khác nhau giữa các artifact",
                )


def check_chunks(kg: KGMemory) -> None:
    """Every chunk has its Source (the title may be empty: warning EMPTY_TITLE)."""
    orphans = [c for c in kg.chunk.values() if c.source_id not in kg.source]
    if orphans:
        raise OnlineStop(
            "CHUNK_MISSING",
            f"{len(orphans)}/{len(kg.chunk)} Chunk không có Source (ví dụ {orphans[0].chunk_id})",
        )


def check_neo4j(kg: KGMemory, gateway: Neo4jGateway) -> None:
    states = gateway.vector_index_states()
    for index in INDEX_OF.values():
        if states.get(index) != "ONLINE":
            raise OnlineStop(
                "INDEX_NOT_ONLINE",
                f"vector index {index} có state={states.get(index)} → chạy index-vectors",
            )
    actual = gateway.counts()
    expected = kg.counts()
    for key in ("entities", "claims", "chunks", "claim_links", "synonym_edges"):
        if actual.get(key) != expected[key]:
            raise OnlineStop(
                "COUNT_MISMATCH",
                f"{key}: Neo4j có {actual.get(key)}, artifact có {expected[key]} → import lại",
            )


def _chunk_chars(kg: KGMemory) -> dict[str, float]:
    sizes = [len(c.text) for c in kg.chunk.values()]
    if not sizes:
        return {"mean": 0.0, "p95": 0, "max": 0}
    return {
        "mean": round(statistics.fmean(sizes), 1),
        "p95": round(percentile([float(s) for s in sizes], 0.95)),
        "max": max(sizes),
    }


def load_scope(
    config: OnlineConfig,
    *,
    gateway: Neo4jGateway | None = None,
    validate: bool = True,
    artifacts: list[Artifact] | None = None,
) -> Scope:
    started = time.perf_counter()
    if artifacts is None:
        artifacts = load_artifacts(config)
    else:
        for a in artifacts:
            check_removed_fields(a)
    warnings: list[str] = []
    backend = config.kg.vector_backend
    if backend == "neo4j":
        if gateway is None:
            raise OnlineStop("NEO4J_UNAVAILABLE", "vector_backend=neo4j nhưng không có kết nối")
        check_hashes(artifacts, gateway)
    else:
        warnings.append("NEO4J_SKIPPED")
    run_ids = [a.graph["run_id"] for a in artifacts]
    scope_id = kg_scope_id(run_ids)
    modes = sorted({artifact_chunk_mode(a) for a in artifacts})
    if len(modes) > 1:
        raise OnlineStop("EMBEDDING_MISMATCH", f"chunk_embed_mode khác nhau giữa artifact: {modes}")
    check_vectors(config, artifacts)
    check_embedding_conflicts(artifacts)
    if validate:
        for a in artifacts:
            issues = validate_artifact(a)
            if issues:
                head = "; ".join(str(i) for i in issues[:5])
                raise OnlineStop(
                    "ARTIFACT_INVALID",
                    f"{len(issues)} lỗi kiểm tra V01-V14 trong {a.directory}: {head}",
                )
    kg = build_kg_memory(artifacts)
    check_chunks(kg)
    warnings += kg.warnings
    vectors = VectorStore(tables_from_artifacts(artifacts), backend=backend, gateway=gateway)
    if backend == "neo4j":
        assert gateway is not None
        check_neo4j(kg, gateway)
    truncated = sum(
        1
        for a in artifacts
        for record in a.embeddings
        if record.kind == "chunk_text" and record.status != "STALE" and record.truncated
    )
    report = {
        "kg_scope_id": scope_id,
        "artifact_run_ids": run_ids,
        "artifact_sha256": [a.sha256 for a in artifacts],
        "counts": kg.counts(),
        "chunk_chars": _chunk_chars(kg),
        "vectors": {kind: len(vectors.ids.get(kind, [])) for kind in KINDS},
        "chunk_embed_mode": modes[0] if modes else None,
        "chunk_vectors_truncated": truncated,
        "negated_claims": sum(c.negated for c in kg.claim.values()),
        "backend": backend,
        "warnings": warnings,
        "load_seconds": round(time.perf_counter() - started, 3),
    }
    return Scope(kg_scope_id=scope_id, kg=kg, vectors=vectors, artifacts=artifacts, report=report)
