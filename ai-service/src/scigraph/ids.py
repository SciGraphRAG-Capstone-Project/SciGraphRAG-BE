"""Deterministic identifiers (spec section 4.1).

Every ID is a pure function of record content. No uuid4, clock or unordered iteration.
"""

from __future__ import annotations

import hashlib
import json
from pathlib import Path
from typing import Any


def sha256_text(value: str) -> str:
    return hashlib.sha256(value.encode("utf-8")).hexdigest()


def sha256_bytes(value: bytes) -> str:
    return hashlib.sha256(value).hexdigest()


def sha256_file(path: Path, *, block_size: int = 1024 * 1024) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        while block := stream.read(block_size):
            digest.update(block)
    return digest.hexdigest()


def canonical_json(value: Any) -> str:
    """Stable JSON used for artifacts and cache keys."""
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"))


def h(*parts: object) -> str:
    raw = "\x1f".join(str(p) for p in parts)
    return hashlib.sha256(raw.encode("utf-8")).hexdigest()[:24]


def source_id(title: str, text: str) -> str:
    return "SRC_" + h(title, sha256_text(text))


def sentence_id(source: str, start: int, end: int) -> str:
    return "SEN_" + h(source, start, end)


def chunk_id(source: str, start: int, end: int, chunker_version: str) -> str:
    return "CHK_" + h(source, start, end, chunker_version)


def mention_id(source: str, start: int, end: int, surface_form: str) -> str:
    """Keyed by source (not chunk) so overlapping chunks yield the same mention ID."""
    return "MEN_" + h(source, start, end, surface_form)


def raw_relation_key(chunk: str, local_relation_id: str) -> str:
    return "REL_" + h(chunk, local_relation_id)


def evidence_id(source: str, start: int, end: int, evidence_text: str) -> str:
    return "EVD_" + h(source, start, end, sha256_text(evidence_text))


def entity_id(name_key: str, first_mention_id: str) -> str:
    """Proper-name entity."""
    return "ENT_" + h(name_key, first_mention_id)


def value_entity_id(normalized_value: str) -> str:
    return "ENT_" + h("value", normalized_value)


def claim_id(subject_entity_id: str, predicate_key: str, object_entity_id: str) -> str:
    return "CLM_" + h(subject_entity_id, predicate_key, object_entity_id)


def event_id(mention_id: str, rule: str, selected_entity_id: str) -> str:
    return "RES_" + h(mention_id, rule, selected_entity_id)


def synonym_id(entity_a: str, entity_b: str) -> str:
    return "SYN_" + h(min(entity_a, entity_b), max(entity_a, entity_b))


def embedding_id(
    owner_id: str,
    kind: str,
    model: str,
    revision: str,
    representation_version: str,
    input_hash: str,
) -> str:
    return "EMB_" + h(owner_id, kind, model, revision, representation_version, input_hash)
