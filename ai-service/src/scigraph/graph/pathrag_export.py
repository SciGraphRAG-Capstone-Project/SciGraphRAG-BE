"""Export a SciGraph artifact to PathRAG's on-disk storage (spec section 10).

Format read from PathRAG commit 32567bfc93605b8393996d5fa9ccdc0edbb865b2 (BUPT-GAMMA/PathRAG):
``storage.py`` (JsonKVStorage -> ``kv_store_{namespace}.json`` with indent 2; NanoVectorDBStorage ->
``vdb_{namespace}.json``; NetworkXStorage -> ``graph_chunk_entity_relation.graphml``, a DiGraph),
``operate.py`` (upper-cased names, ``<SEP>`` joins, edge weights summed on merge, vector ids
``ent-``/``rel-`` + md5, vector contents) and nano-vectordb 0.0.4.3 (``{"embedding_dim", "data",
"matrix"}``, matrix = base64 float32, L2-normalized).
"""

from __future__ import annotations

import base64
import importlib
import json
from hashlib import md5
from pathlib import Path
from typing import Any

import numpy as np

from scigraph.embed.encoder import Encoder
from scigraph.embed.representations import fact_text, profile_text, select_facts
from scigraph.io.artifact import Artifact, write_json_atomic, write_text_atomic

PATHRAG_COMMIT = "32567bfc93605b8393996d5fa9ccdc0edbb865b2"
NANO_VECTORDB_VERSION = "0.0.4.3"
GRAPH_FIELD_SEP = "<SEP>"
ENTITY_TYPE = "UNKNOWN"


def compute_mdhash_id(content: str, prefix: str = "") -> str:
    return prefix + md5(content.encode()).hexdigest()


def node_names(artifact: Artifact) -> dict[str, str]:
    """entity_id -> PathRAG node name = name_key (already upper case, as PathRAG). Name entities
    have unique name_keys; a value entity with the same key gets ``[entity_id]`` (D-M10-2)."""
    names: dict[str, str] = {}
    used: set[str] = set()
    ordered = sorted(artifact.entities, key=lambda e: (e.is_value, e.entity_id))
    for entity in ordered:
        name = entity.name_key
        if name in used:
            name = f"{entity.name_key} [{entity.entity_id}]"
        used.add(name)
        names[entity.entity_id] = name
    return names


def _vdb(rows: list[dict[str, Any]], contents: list[str], encoder: Encoder) -> dict[str, Any]:
    vectors = encoder.encode(contents) if contents else np.zeros((0, encoder.dimension))
    vectors = np.asarray(vectors, dtype=np.float32)
    if len(vectors):
        vectors = vectors / np.linalg.norm(vectors, axis=-1, keepdims=True)
    matrix = vectors.astype(np.float32).reshape(-1, encoder.dimension)
    return {
        "embedding_dim": encoder.dimension,
        "data": rows,
        "matrix": base64.b64encode(matrix.tobytes()).decode(),
    }


def _write_pathrag_json(path: Path, value: Any, *, indent: int | None) -> None:
    write_text_atomic(path, json.dumps(value, ensure_ascii=False, indent=indent))


def export_pathrag(artifact: Artifact, out_dir: Path, *, encoder: Encoder) -> dict[str, Any]:
    nx = importlib.import_module("networkx")
    out_dir.mkdir(parents=True, exist_ok=True)
    names = node_names(artifact)
    entities = {e.entity_id: e for e in artifact.entities}
    evidence = {e.evidence_id: e for e in artifact.evidence}
    chunks_of = {m.mention_id: m.chunk_ids for m in artifact.mentions}
    profiles = {
        r.owner_id: r.text
        for r in artifact.embeddings
        if r.kind == "entity_profile" and r.status != "STALE"
    }
    max_facts = int(artifact.run_config.get("config", {}).get("profile", {}).get("max_facts", 3))

    entity_chunks: dict[str, set[str]] = {}
    for entity in artifact.entities:
        found: set[str] = set()
        for item in entity.mention_ids:
            found.update(chunks_of.get(item, []))
        entity_chunks[entity.entity_id] = found

    graph = nx.DiGraph()
    entity_rows: list[dict[str, Any]] = []
    entity_contents: list[str] = []
    for entity in artifact.entities:
        name = names[entity.entity_id]
        description = profiles.get(entity.entity_id) or profile_text(
            entity, select_facts(entity.entity_id, artifact.claims, evidence, max_facts), entities
        )
        graph.add_node(
            name,
            entity_type=ENTITY_TYPE,
            description=description,
            source_id=GRAPH_FIELD_SEP.join(sorted(entity_chunks[entity.entity_id])),
        )
        entity_rows.append({"__id__": compute_mdhash_id(name, prefix="ent-"), "entity_name": name})
        entity_contents.append(name + description)

    edges: dict[tuple[str, str], list[dict[str, Any]]] = {}
    for claim in artifact.claims:
        text = evidence[claim.evidence_ids[0]].text
        key = (names[claim.subject_entity_id], names[claim.object_entity_id])
        edges.setdefault(key, []).append(
            {
                "weight": 1.0,
                "description": f"{fact_text(claim, entities)}. Evidence: {text}",
                "keywords": claim.predicate_key,
                "source_id": claim.chunk_ids,
            }
        )
    for edge in artifact.synonym_edges:
        a, b = entities[edge.entity_id_a].canonical_name, entities[edge.entity_id_b].canonical_name
        key = (names[edge.entity_id_a], names[edge.entity_id_b])
        edges.setdefault(key, []).append(
            {
                "weight": float(edge.weight),
                "description": (
                    f"{a} may refer to the same entity as {b} (similarity {edge.weight:.2f})"
                ),
                "keywords": "possible alias",
                "source_id": sorted(
                    entity_chunks[edge.entity_id_a] | entity_chunks[edge.entity_id_b]
                ),
            }
        )

    relation_rows: list[dict[str, Any]] = []
    relation_contents: list[str] = []
    for (src, tgt), parts in edges.items():  # merged like PathRAG _merge_edges_then_upsert
        weight = sum(p["weight"] for p in parts)
        description = GRAPH_FIELD_SEP.join(sorted({p["description"] for p in parts}))
        keywords = GRAPH_FIELD_SEP.join(sorted({p["keywords"] for p in parts}))
        source_id = GRAPH_FIELD_SEP.join(sorted({c for p in parts for c in p["source_id"]}))
        graph.add_edge(
            src, tgt, weight=weight, description=description, keywords=keywords, source_id=source_id
        )
        relation_rows.append(
            {"__id__": compute_mdhash_id(src + tgt, prefix="rel-"), "src_id": src, "tgt_id": tgt}
        )
        relation_contents.append(keywords + src + tgt + description)

    nx.write_graphml(graph, out_dir / "graph_chunk_entity_relation.graphml")
    order: dict[str, int] = {}
    text_chunks: dict[str, Any] = {}
    for chunk in sorted(artifact.chunks, key=lambda c: (c.source_id, c.start, c.end)):
        index = order.get(chunk.source_id, 0)
        order[chunk.source_id] = index + 1
        text_chunks[chunk.chunk_id] = {
            "tokens": len(chunk.text.split()),  # D-M10-3: whitespace tokens, not tiktoken
            "content": chunk.text,
            "chunk_order_index": index,
            "full_doc_id": chunk.source_id,
        }
    _write_pathrag_json(out_dir / "kv_store_text_chunks.json", text_chunks, indent=2)
    _write_pathrag_json(
        out_dir / "kv_store_full_docs.json",
        {s.source_id: {"content": s.text} for s in artifact.sources},
        indent=2,
    )
    _write_pathrag_json(out_dir / "kv_store_llm_response_cache.json", {}, indent=2)
    _write_pathrag_json(
        out_dir / "vdb_entities.json", _vdb(entity_rows, entity_contents, encoder), indent=None
    )
    _write_pathrag_json(
        out_dir / "vdb_relationships.json",
        _vdb(relation_rows, relation_contents, encoder),
        indent=None,
    )
    chunk_ids = list(text_chunks)
    _write_pathrag_json(
        out_dir / "vdb_chunks.json",
        _vdb(
            [{"__id__": cid} for cid in chunk_ids],
            [text_chunks[cid]["content"] for cid in chunk_ids],
            encoder,
        ),
        indent=None,
    )
    manifest = {
        "run_id": artifact.graph["run_id"],
        "config_hash": artifact.graph["config_hash"],
        "artifact_sha256": artifact.sha256,
        "pathrag_commit": PATHRAG_COMMIT,
        "nano_vectordb_format": NANO_VECTORDB_VERSION,
        "nodes": graph.number_of_nodes(),
        "edges": graph.number_of_edges(),
        "chunks": len(text_chunks),
        "claims": len(artifact.claims),
        "synonym_edges": len(artifact.synonym_edges),
        "embedding": {
            "model": encoder.model_id,
            "revision": encoder.revision,
            "dimension": encoder.dimension,
        },
        "files": sorted(
            {p.name for p in out_dir.iterdir() if p.is_file()} | {"pathrag_export_manifest.json"}
        ),
    }
    write_json_atomic(out_dir / "pathrag_export_manifest.json", manifest, pretty=True)
    return manifest
