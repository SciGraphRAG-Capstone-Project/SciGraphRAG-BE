"""KG statistics from an artifact (spec 9.2) -> kg_stats.json, and the pronoun sample for the
manual check of experiment E2 -> pronoun_sample.jsonl."""

from __future__ import annotations

import json
import random
from collections import Counter
from typing import Any

from scigraph.config import OpenIESection
from scigraph.extract.evidence import PRONOUN_REJECTIONS
from scigraph.extract.openie import chunk_input
from scigraph.io.artifact import Artifact
from scigraph.models import RESOLUTION_RULES, Mention
from scigraph.resolve import SHORT_NAME_AMBIGUOUS
from scigraph.text.fold import fold_key


class _UnionFind:
    def __init__(self, items: list[str]) -> None:
        self.parent = {item: item for item in items}

    def find(self, item: str) -> str:
        while self.parent[item] != item:
            self.parent[item] = self.parent[self.parent[item]]
            item = self.parent[item]
        return item

    def union(self, a: str, b: str) -> None:
        ra, rb = self.find(a), self.find(b)
        if ra != rb:
            self.parent[max(ra, rb)] = min(ra, rb)


def kg_statistics(artifact: Artifact) -> dict[str, Any]:
    entity_ids = [e.entity_id for e in artifact.entities]
    links = [(c.subject_entity_id, c.object_entity_id) for c in artifact.claims]
    links += [(s.entity_id_a, s.entity_id_b) for s in artifact.synonym_edges]
    union = _UnionFind(entity_ids)
    degree: Counter[str] = Counter()
    for a, b in links:
        union.union(a, b)
        degree[a] += 1
        degree[b] += 1
    sizes = Counter(union.find(e) for e in entity_ids)
    n_entities = len(entity_ids)
    n_claims = len(artifact.claims)
    isolated = sum(1 for e in entity_ids if degree[e] == 0)
    rules = Counter(e.rule for e in artifact.resolution_events)
    # Entities that a looser key (no accents, no punctuation) would put together.
    folded: dict[str, int] = Counter(
        fold_key(e.canonical_name) for e in artifact.entities if not e.is_value
    )
    loose_pairs = sum(n * (n - 1) // 2 for key, n in folded.items() if key and n > 1)
    n_relations = len(artifact.raw_relations)
    with_pronoun = sum(
        r.subject_pronoun is not None or r.object_pronoun is not None
        for r in artifact.raw_relations
    )
    to_candidate = sum(
        r.subject_from_candidate or r.object_from_candidate for r in artifact.raw_relations
    )
    to_first = sum(
        r.subject_is_first_name or r.object_is_first_name for r in artifact.raw_relations
    )
    error_codes = Counter(e.code for e in artifact.errors)
    return {
        "run_id": artifact.graph["run_id"],
        "config_hash": artifact.graph["config_hash"],
        "entities": n_entities,
        "value_entities": sum(e.is_value for e in artifact.entities),
        "claims": n_claims,
        "synonym_edges": len(artifact.synonym_edges),
        "resolution_rules": {rule: rules.get(rule, 0) for rule in RESOLUTION_RULES},
        "connected_components": len(sizes),
        "largest_component_entities": max(sizes.values()) if sizes else 0,
        "largest_component_share": (max(sizes.values()) / n_entities) if n_entities else 0.0,
        "isolated_entities": isolated,
        "isolated_entity_share": isolated / n_entities if n_entities else 0.0,
        "entities_in_2plus_sources": sum(len(e.source_ids) >= 2 for e in artifact.entities),
        "relations_per_chunk": (
            len(artifact.raw_relations) / len(artifact.chunks) if artifact.chunks else 0.0
        ),
        "claims_with_resolved_from_share": (
            sum(bool(c.resolved_from) for c in artifact.claims) / n_claims if n_claims else 0.0
        ),
        "pronouns": {
            "relations_with_pronoun": with_pronoun,
            "relations_with_pronoun_share": with_pronoun / n_relations if n_relations else 0.0,
            "relations_to_candidate": to_candidate,
            "relations_to_candidate_share": to_candidate / n_relations if n_relations else 0.0,
            "relations_to_first_name": to_first,
            "pronoun_relations_to_first_name_share": (
                to_first / with_pronoun if with_pronoun else 0.0
            ),
            "rejected_by_code": {code: error_codes.get(code, 0) for code in PRONOUN_REJECTIONS},
            "short_name_merges": rules.get("SHORT_NAME", 0),
            "short_name_ambiguous": sum(
                e.reason == SHORT_NAME_AMBIGUOUS for e in artifact.resolution_events
            ),
        },
        "entity_pairs_same_key_without_accents_punctuation": loose_pairs,
        "component_size_histogram": dict(sorted(Counter(sizes.values()).items())),
    }


def pronoun_sample(artifact: Artifact, n: int, seed: int) -> list[dict[str, Any]]:
    """``n`` RawRelations with a replaced pronoun, drawn with ``random.Random(seed)`` from the list
    sorted by raw_relation_key (deterministic), for the manual precision check (spec 9.2).

    Each row also holds the earlier names sent to Qwen for that chunk (rebuilt with K4.1 and the
    run's ``openie`` settings), with the page-subject label."""
    chunk = {c.chunk_id: c for c in artifact.chunks}
    mention = {m.mention_id: m for m in artifact.mentions}
    openie = (artifact.run_config.get("config") or {}).get("openie") or {}
    defaults = OpenIESection()
    max_candidates = int(
        openie.get("max_antecedent_candidates", defaults.max_antecedent_candidates)
    )
    include_first = bool(openie.get("include_first_name", defaults.include_first_name))
    in_chunk: dict[str, list[Mention]] = {}
    of_source: dict[str, list[Mention]] = {}
    for m in artifact.mentions:
        of_source.setdefault(m.source_id, []).append(m)
        for cid in m.chunk_ids:
            in_chunk.setdefault(cid, []).append(m)
    evidence = {e.evidence_id: e for e in artifact.evidence}
    pool = sorted(
        (
            r
            for r in artifact.raw_relations
            if r.subject_pronoun is not None or r.object_pronoun is not None
        ),
        key=lambda r: r.raw_relation_key,
    )
    picked = random.Random(seed).sample(pool, min(n, len(pool)))
    rows = []
    for r in sorted(picked, key=lambda r: r.raw_relation_key):
        subject, obj = mention[r.subject_mention_id], mention[r.object_mention_id]
        ch = chunk[r.chunk_id]
        given = chunk_input(
            ch,
            in_chunk.get(r.chunk_id, []),
            of_source.get(ch.source_id, []),
            max_candidates,
            include_first_name=include_first,
        )
        rows.append(
            {
                "raw_relation_key": r.raw_relation_key,
                "chunk_id": r.chunk_id,
                "chunk_text": chunk[r.chunk_id].text,
                "subject": subject.surface_form,
                "subject_pronoun": r.subject_pronoun,
                "subject_from_candidate": r.subject_from_candidate,
                "relation_text": r.relation_text,
                "object": obj.surface_form,
                "object_pronoun": r.object_pronoun,
                "object_from_candidate": r.object_from_candidate,
                "chosen_is_first_name": r.subject_is_first_name or r.object_is_first_name,
                "candidates": json.loads(given.candidates_json),
                "evidence": evidence[r.evidence_id].text,
                "llm_quote": r.llm_quote,
                "label": None,
            }
        )
    return rows
