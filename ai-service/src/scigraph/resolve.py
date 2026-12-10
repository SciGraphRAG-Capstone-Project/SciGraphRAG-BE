"""K5: entity resolution without an LLM, plus SYNONYM_OF candidate edges (spec K5.1-K5.5).

Merge keys: ``normalize_value`` for values; for names the PathRAG-style ``name_key`` and the
SHORT_NAME rule (a one-word name merges into the only earlier full name of the same page that
ends with it). Every decision is a ResolutionEvent. Pronouns never reach this step: Qwen already
replaced them by mention ids at K4.
"""

from __future__ import annotations

import re
from dataclasses import dataclass, field
from typing import TYPE_CHECKING

import numpy as np

from scigraph import ids
from scigraph.config import ResolutionSection
from scigraph.embed.encoder import Encoder
from scigraph.models import (
    Entity,
    ErrorRecord,
    Mention,
    RawRelation,
    ResolutionEvent,
    Source,
    SynonymEdge,
    SynonymEvent,
)
from scigraph.online.synonym import numbers, value_like
from scigraph.text.normalize import collapse_spaces, name_key, normalize_value

if TYPE_CHECKING:
    from scigraph.extract.ner import CachedName

STAGE = "k5_resolve"
SHORT_NAME_AMBIGUOUS = "short_name_ambiguous"
_FINAL_PAREN = re.compile(r"\s*\([^()]*\)\s*$")  # same as online.kg_memory.strip_paren


def strip_paren(title: str) -> str:
    """Drop one "(...)" group at the end: "Polish-Russian War (film)" -> "Polish-Russian War"."""
    return _FINAL_PAREN.sub("", title, count=1)


def title_matches(canonical_name: str, title: str) -> bool:
    """K5.4b: name_key(canonical) == name_key(th), or name_key(th) starts with
    name_key(canonical) + "," ("ERNEST I" and "ERNEST I, PRINCE OF ANHALT-DESSAU")."""
    key, title_key = name_key(canonical_name), name_key(title)
    return bool(key) and (key == title_key or title_key.startswith(key + ","))


@dataclass
class _Builder:
    entity_id: str
    canonical_name: str
    name_key: str
    is_value: bool
    normalized_value: str | None
    aliases: list[str] = field(default_factory=list)
    mention_ids: list[str] = field(default_factory=list)
    source_ids: list[str] = field(default_factory=list)

    def add_mention(self, mention: Mention) -> None:
        if mention.mention_id not in self.mention_ids:
            self.mention_ids.append(mention.mention_id)
        if mention.source_id not in self.source_ids:
            self.source_ids.append(mention.source_id)
        surface = mention.surface_form
        if surface != self.canonical_name and surface not in self.aliases:
            self.aliases.append(surface)

    def to_entity(self) -> Entity:
        return Entity(
            entity_id=self.entity_id,
            canonical_name=self.canonical_name,
            name_key=self.name_key,
            aliases=list(self.aliases),
            is_value=self.is_value,
            normalized_value=self.normalized_value,
            mention_ids=list(self.mention_ids),
            source_ids=list(self.source_ids),
        )


@dataclass
class ResolutionResult:
    entities: list[Entity]
    mention_entity: dict[str, str]  # MEN_ -> ENT_
    events: list[ResolutionEvent]
    synonym_edges: list[SynonymEdge]
    synonym_events: list[SynonymEvent]
    errors: list[ErrorRecord] = field(default_factory=list)
    title_name_stats: dict[str, int] = field(default_factory=dict)  # K5.4c counts


def _order(m: Mention) -> tuple[int, int, str]:
    return (m.start, m.end, m.mention_id)


def short_name_full_names(x: Mention, source_mentions: list[Mention]) -> dict[str, Mention]:
    """K5.4: F(x) as {name_key of y: earliest such y}; empty when x is not a one-word name.

    y: a name mention of the same source that starts before x, has at least two words (split on
    whitespace), and whose last word equals name_key(x)."""
    key = name_key(x.surface_form)
    if x.is_value or len(key.split()) != 1 or key != key.strip():
        return {}
    found: dict[str, Mention] = {}
    for y in sorted(source_mentions, key=_order):
        if y.source_id != x.source_id or y.is_value or not y.start < x.start:
            continue
        y_key = name_key(y.surface_form)
        words = y_key.split()
        if len(words) >= 2 and words[-1] == key:
            found.setdefault(y_key, y)
    return found


def resolve_entities(
    sources: list[Source],
    mentions: list[Mention],
    raw_relations: list[RawRelation],
    encoder: Encoder,
    config: ResolutionSection,
    cached_names: dict[str, list[CachedName]] | None = None,
) -> ResolutionResult:
    """K5. ``cached_names`` (K5.4c, only with ``config.title_name_alias``) are the K3 names of a
    second prompt read from the LLM cache by ``extract.ner.cached_ner_names``."""
    mention_by_id = {m.mention_id: m for m in mentions}
    mentions_of_source: dict[str, list[Mention]] = {}
    for m in mentions:
        mentions_of_source.setdefault(m.source_id, []).append(m)

    def full_names_of(m: Mention) -> dict[str, Mention]:
        if not config.short_name_rule:
            return {}
        return short_name_full_names(m, mentions_of_source[m.source_id])

    # K5.2: active mentions, plus the one full name of every active SHORT_NAME mention
    active = {mid for r in raw_relations for mid in (r.subject_mention_id, r.object_mention_id)}
    to_process = set(active)
    for mid in sorted(active):
        found = full_names_of(mention_by_id[mid])
        if len(found) == 1:
            to_process.add(next(iter(found.values())).mention_id)

    builders: list[_Builder] = []
    by_id: dict[str, _Builder] = {}
    by_name: dict[str, str] = {}
    by_value: dict[str, str] = {}
    mention_entity: dict[str, str] = {}
    events: list[ResolutionEvent] = []

    def record(m: Mention, rule: str, builder: _Builder, reason: str) -> None:
        builder.add_mention(m)
        mention_entity[m.mention_id] = builder.entity_id
        events.append(
            ResolutionEvent(
                event_id=ids.event_id(m.mention_id, rule, builder.entity_id),
                order=len(events),
                mention_id=m.mention_id,
                rule=rule,  # type: ignore[arg-type]
                selected_entity_id=builder.entity_id,
                reason=reason,
            )
        )

    def new_builder(entity_id: str, mention: Mention, value: str | None) -> _Builder:
        builder = _Builder(
            entity_id=entity_id,
            canonical_name=mention.surface_form,
            name_key=name_key(mention.surface_form),
            is_value=value is not None,
            normalized_value=value,
        )
        builders.append(builder)
        by_id[entity_id] = builder
        return builder

    # K5.3: by source_id, then mentions by start
    by_source: dict[str, list[Mention]] = {}
    for mid in to_process:
        m = mention_by_id[mid]
        by_source.setdefault(m.source_id, []).append(m)
    for source in sorted(sources, key=lambda s: s.source_id):
        for m in sorted(by_source.get(source.source_id, []), key=_order):
            if m.is_value:  # rule 1
                value = normalize_value(m.surface_form)
                if value in by_value:
                    record(m, "VALUE", by_id[by_value[value]], f"normalized value {value!r}")
                else:
                    builder = new_builder(ids.value_entity_id(value), m, value)
                    by_value[value] = builder.entity_id
                    record(m, "VALUE", builder, f"new normalized value {value!r}")
                continue
            key = name_key(m.surface_form)
            found = full_names_of(m)
            if len(found) == 1:  # rule 2
                ((full_key, full),) = found.items()
                if full.mention_id in mention_entity:
                    builder = by_id[mention_entity[full.mention_id]]
                    record(m, "SHORT_NAME", builder, f"last word of {full_key!r}")
                    continue
            ambiguous = len(found) >= 2
            if key in by_name:  # rule 3
                reason = SHORT_NAME_AMBIGUOUS if ambiguous else f"name_key {key!r}"
                record(m, "EXACT_NAME", by_id[by_name[key]], reason)
            else:  # rule 4
                builder = new_builder(ids.entity_id(key, m.mention_id), m, None)
                by_name[key] = builder.entity_id
                reason = SHORT_NAME_AMBIGUOUS if ambiguous else f"new name_key {key!r}"
                record(m, "NEW", builder, reason)

    if config.demonym_alias:
        raise NotImplementedError(
            "resolution.demonym_alias=true is not implemented (O4, docs/DECISIONS.md D-O1-6)"
        )
    if config.title_alias:  # K5.4b, after K5.3
        title_aliases(sources, mention_by_id, mention_entity, by_id, events)
    title_name_stats: dict[str, int] = {}
    if config.title_name_alias:  # K5.4c, after K5.4b
        if cached_names is None:
            raise ValueError("resolution.title_name_alias=true needs the cached K3 names")
        title_name_stats = title_name_aliases(
            cached_names, mention_by_id, mention_entity, by_id, events
        )

    entities = [b.to_entity() for b in builders]
    edges, synonym_events = synonym_edges(entities, raw_relations, mention_entity, encoder, config)
    return ResolutionResult(
        entities=entities,
        mention_entity=mention_entity,
        events=events,
        synonym_edges=edges,
        synonym_events=synonym_events,
        title_name_stats=title_name_stats,
    )


def name_tokens(key: str) -> list[str]:
    """Word tokens of a name or name_key (K5.4c); punctuation and spaces only separate."""
    return re.findall(r"\w+", name_key(key))


def contains_tokens(tokens: list[str], part: list[str]) -> bool:
    """True when ``part`` (not empty) occurs in ``tokens`` as a run of whole tokens."""
    n = len(part)
    return n > 0 and any(tokens[i : i + n] == part for i in range(len(tokens) - n + 1))


def title_name_aliases(
    cached_names: dict[str, list[CachedName]],
    mention_by_id: dict[str, Mention],
    mention_entity: dict[str, str],
    by_id: dict[str, _Builder],
    events: list[ResolutionEvent],
) -> dict[str, int]:
    """K5.4c (M29d, docs/DECISIONS.md D-M29d-1): a name of the second K3 prompt in chunk c that
    contains, as whole tokens, the name_key of exactly ONE old non-value entity with a mention in
    c becomes an alias of that entity (when its name_key differs from the entity's and it is not
    an alias yet). No node, no merge, no claim; the names never reach K4. One TITLE_NAME_ALIAS
    event per (entity, its earliest mention in c) that got an alias. Returns counts."""
    in_chunk: dict[str, dict[str, tuple[int, int, str]]] = {}
    for mid, eid in mention_entity.items():
        if by_id[eid].is_value:
            continue
        m = mention_by_id[mid]
        for cid in m.chunk_ids:
            per_chunk = in_chunk.setdefault(cid, {})
            key = _order(m)
            if eid not in per_chunk or key < per_chunk[eid]:
                per_chunk[eid] = key
    stats = {"names": 0, "no_entity": 0, "ambiguous": 0, "same_name": 0, "aliases_added": 0}
    added: dict[tuple[str, str], list[str]] = {}
    for cid in sorted(cached_names):
        per_chunk = in_chunk.get(cid, {})
        for name in sorted(cached_names[cid], key=lambda n: (n.start, n.end, n.surface)):
            if name.is_value:
                continue
            stats["names"] += 1
            alias = collapse_spaces(name.surface)
            tokens = name_tokens(alias)
            hits = [
                eid
                for eid in sorted(per_chunk)
                if contains_tokens(tokens, name_tokens(by_id[eid].canonical_name))
            ]
            if not hits:
                stats["no_entity"] += 1
                continue
            if len(hits) > 1:
                stats["ambiguous"] += 1
                continue
            builder = by_id[hits[0]]
            if name_key(alias) == builder.name_key or alias in builder.aliases:
                stats["same_name"] += 1
                continue
            builder.aliases.append(alias)
            stats["aliases_added"] += 1
            added.setdefault((per_chunk[hits[0]][2], hits[0]), []).append(alias)
    for (mid, eid), aliases in added.items():
        events.append(
            ResolutionEvent(
                event_id=ids.event_id(mid, "TITLE_NAME_ALIAS", eid),
                order=len(events),
                mention_id=mid,
                rule="TITLE_NAME_ALIAS",
                selected_entity_id=eid,
                reason="K3 name " + "; ".join(repr(a) for a in aliases),
            )
        )
    stats["events"] = len(added)
    return stats


def title_aliases(
    sources: list[Source],
    mention_by_id: dict[str, Mention],
    mention_entity: dict[str, str],
    by_id: dict[str, _Builder],
    events: list[ResolutionEvent],
) -> None:
    """K5.4b (O1.2): the page title becomes an alias of an entity that already exists.

    For every Source s (by source_id): t = ws(s.title), th = strip_paren(t). Candidates are the
    non-value entities with a mention in s whose canonical name matches th (``title_matches``);
    the one whose earliest mention in s comes first wins (ties: entity_id). t and th are added
    to its aliases when they differ from the canonical name and are not there yet. No node, no
    merge, no edge. One TITLE_ALIAS event per entity that got an alias; its mention_id is the
    entity's earliest mention in s."""
    first_in_source: dict[str, dict[str, tuple[int, int, str]]] = {}
    for mid, eid in mention_entity.items():
        m = mention_by_id[mid]
        if by_id[eid].is_value:
            continue
        per_source = first_in_source.setdefault(m.source_id, {})
        key = _order(m)
        if eid not in per_source or key < per_source[eid]:
            per_source[eid] = key
    for source in sorted(sources, key=lambda s: s.source_id):
        t = collapse_spaces(source.title)
        th = strip_paren(t)
        candidates = [
            (first, eid)
            for eid, first in first_in_source.get(source.source_id, {}).items()
            if title_matches(by_id[eid].canonical_name, th)
        ]
        if not candidates:
            continue
        first, eid = min(candidates, key=lambda c: (c[0][0], c[1]))  # start, then entity_id
        first_mid = first[2]
        builder = by_id[eid]
        added = []
        for alias in dict.fromkeys((t, th)):
            if alias and alias != builder.canonical_name and alias not in builder.aliases:
                builder.aliases.append(alias)
                added.append(alias)
        if added:
            events.append(
                ResolutionEvent(
                    event_id=ids.event_id(first_mid, "TITLE_ALIAS", eid),
                    order=len(events),
                    mention_id=first_mid,
                    rule="TITLE_ALIAS",
                    selected_entity_id=eid,
                    reason="page title " + "; ".join(repr(a) for a in added),
                )
            )


def synonym_filter(
    a: Entity, b: Entity, direct: set[tuple[str, str]], name_filters: bool = True
) -> str | None:
    """K5.5 step 4: first matching filter, or None when the pair may be linked.

    O3 adds ``value_like`` (a canonical name without any letter) and ``number_mismatch`` (both
    names hold numbers, digit runs or Roman numerals as in Online spec 09 F3, and the sets
    differ) between the two filters that were there; ``name_filters=False`` turns them off."""
    if a.is_value or b.is_value:
        return "value_mismatch"
    if name_filters:
        if value_like(a.canonical_name) or value_like(b.canonical_name):
            return "value_like"
        num_a, num_b = numbers(a.canonical_name), numbers(b.canonical_name)
        if num_a and num_b and num_a != num_b:
            return "number_mismatch"
    if (min(a.entity_id, b.entity_id), max(a.entity_id, b.entity_id)) in direct:
        return "direct_relation"
    return None


def synonym_edges(
    entities: list[Entity],
    raw_relations: list[RawRelation],
    mention_entity: dict[str, str],
    encoder: Encoder,
    config: ResolutionSection,
) -> tuple[list[SynonymEdge], list[SynonymEvent]]:
    """K5.5: canonical-name cosine, top-k neighbours, threshold, value / direct-relation filters."""
    pool = [e for e in entities if not e.is_value]
    if len(pool) < 2:
        return [], []
    vectors = encoder.encode([e.canonical_name for e in pool]).astype(np.float64)
    direct: set[tuple[str, str]] = set()
    for relation in raw_relations:
        a = mention_entity.get(relation.subject_mention_id)
        b = mention_entity.get(relation.object_mention_id)
        if a and b and a != b:
            direct.add((min(a, b), max(a, b)))
    k = min(config.synonym_top_k, len(pool) - 1)
    pairs: set[tuple[int, int]] = set()
    block = 1024
    for start in range(0, len(pool), block):
        sims = vectors[start : start + block] @ vectors.T
        for offset, row in enumerate(sims):
            i = start + offset
            row[i] = -np.inf
            if len(row) > 4 * (k + 1):
                top = np.argpartition(-row, k)[: k + 1]
                order = top[np.lexsort((top, -row[top]))][:k]
            else:
                order = np.lexsort((np.arange(len(row)), -row))[:k]  # cos desc, then index asc
            for j in order:
                pairs.add((min(i, int(j)), max(i, int(j))))
    by_id = {e.entity_id: e for e in pool}
    edges: list[SynonymEdge] = []
    events: list[SynonymEvent] = []
    for i, j in sorted(pairs):
        cos = round(float(np.dot(vectors[i], vectors[j])), 6)
        if cos < config.synonym_min_cos:
            continue
        a_id, b_id = sorted((pool[i].entity_id, pool[j].entity_id))
        reason = synonym_filter(by_id[a_id], by_id[b_id], direct, config.synonym_name_filters)
        sid = ids.synonym_id(a_id, b_id)
        events.append(
            SynonymEvent(
                synonym_id=sid,
                entity_id_a=a_id,
                entity_id_b=b_id,
                cos=cos,
                source="cosine",
                decision="FILTERED" if reason else "LINK",
                filter_reason=reason,  # type: ignore[arg-type]
            )
        )
        if reason is None:
            edges.append(
                SynonymEdge(synonym_id=sid, entity_id_a=a_id, entity_id_b=b_id, weight=cos)
            )
    return edges, events
