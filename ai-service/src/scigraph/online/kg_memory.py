"""In-memory KG for the Online flow (spec 02 Q1.3).

Built from one or more Offline artifacts. IDs are content hashes, so several artifacts are merged
by ID; the same ID with different content stops the run (ARTIFACT_CONFLICT). Every adjacency list
is sorted by ID so traversal is deterministic. Names are compared by the Offline ``name_key``
(K6.1). Each Evidence is attached to the chunk that holds it (``evidence.chunk_id``), which Q8
prints next to the paths.
"""

from __future__ import annotations

import re
from collections.abc import Iterable
from dataclasses import dataclass, field

from scigraph.claims import is_negated
from scigraph.io.artifact import Artifact
from scigraph.online.config import OnlineStop
from scigraph.text.normalize import name_key


@dataclass(slots=True, frozen=True)
class EntityInfo:
    entity_id: str
    canonical_name: str
    name_key: str
    aliases: tuple[str, ...]
    alias_keys: tuple[str, ...]  # name_key of every alias, deduplicated, in alias order
    is_value: bool
    normalized_value: str | None

    @property
    def keys(self) -> frozenset[str]:
        """name_key of the canonical name and of every alias."""
        return frozenset((self.name_key, *self.alias_keys))


@dataclass(slots=True, frozen=True)
class ClaimInfo:
    claim_id: str
    subject: str
    object: str
    predicate: str
    predicate_key: str
    negated: bool  # predicate_key holds the token not / never / no (Offline K8.1, V11)
    evidence_id: str  # primary evidence: smallest (source_id, start), ties by evidence_id
    evidence_ids: tuple[str, ...]
    chunk_ids: tuple[str, ...]


@dataclass(slots=True, frozen=True)
class EvidenceInfo:
    evidence_id: str
    text: str
    source_id: str
    start: int
    end: int
    chunk_id: str


@dataclass(slots=True, frozen=True)
class SourceInfo:
    source_id: str
    title: str
    text: str = ""  # the Source text of K1 (spec 06b A: a short Source is one passage)


@dataclass(slots=True, frozen=True)
class ChunkInfo:
    chunk_id: str
    source_id: str
    start: int
    end: int
    text: str  # source.text[start:end], without the C2 context block


@dataclass(slots=True, frozen=True)
class SynonymInfo:
    synonym_id: str
    entity_a: str
    entity_b: str
    weight: float


@dataclass
class KGMemory:
    entity: dict[str, EntityInfo] = field(default_factory=dict)
    claim: dict[str, ClaimInfo] = field(default_factory=dict)
    evidence: dict[str, EvidenceInfo] = field(default_factory=dict)
    source: dict[str, SourceInfo] = field(default_factory=dict)
    chunk: dict[str, ChunkInfo] = field(default_factory=dict)
    synonym: dict[str, SynonymInfo] = field(default_factory=dict)
    out: dict[str, list[tuple[str, str]]] = field(default_factory=dict)
    in_: dict[str, list[tuple[str, str]]] = field(default_factory=dict)
    syn: dict[str, list[tuple[str, float, str]]] = field(default_factory=dict)
    by_name_key: dict[str, list[str]] = field(default_factory=dict)
    by_alias_key: dict[str, list[str]] = field(default_factory=dict)
    by_value: dict[str, list[str]] = field(default_factory=dict)
    source_chunks: dict[str, list[str]] = field(default_factory=dict)  # sorted (start, chunk_id)
    by_title_key: dict[str, list[str]] = field(default_factory=dict)  # name_key(strip_paren(title))
    warnings: list[str] = field(default_factory=list)

    # --- helpers used by Q4-Q8 ---------------------------------------------------------------
    def name(self, entity_id: str) -> str:
        return self.entity[entity_id].canonical_name

    def synonym_pair(self, a: str, b: str) -> bool:
        return any(other == b for other, _, _ in self.syn.get(a, ()))

    def neighbours(self, entity_id: str) -> Iterable[str]:
        for _, other in self.out.get(entity_id, ()):
            yield other
        for _, other in self.in_.get(entity_id, ()):
            yield other

    def claim_chunk(self, claim_id: str) -> str:
        """The one chunk of a claim hop: the chunk of the claim's primary evidence."""
        return self.evidence[self.claim[claim_id].evidence_id].chunk_id

    def source_title(self, source_id: str) -> str:
        info = self.source.get(source_id)
        return info.title if info is not None else ""

    def counts(self) -> dict[str, int]:
        return {
            "entities": len(self.entity),
            "claims": len(self.claim),
            "claim_links": len(self.claim),
            "synonym_edges": len(self.synonym),
            "evidence": len(self.evidence),
            "sources": len(self.source),
            "chunks": len(self.chunk),
        }


_FINAL_PAREN = re.compile(r"\s*\([^()]*\)\s*$")


def strip_paren(title: str) -> str:
    """Drop one "(...)" group at the end of a title: "Polish-Russian War (film)" -> "Polish-Russian
    War" (spec 06b 4.2)."""
    return _FINAL_PAREN.sub("", title, count=1)


def _merge(target: dict, key: str, value: object, what: str) -> None:
    old = target.get(key)
    if old is None:
        target[key] = value
    elif old != value:
        raise OnlineStop(
            "ARTIFACT_CONFLICT", f"{what} {key} có nội dung khác nhau giữa các artifact"
        )


def _alias_keys(aliases: list[str]) -> tuple[str, ...]:
    keys: list[str] = []
    for alias in aliases:
        k = name_key(alias)
        if k and k not in keys:
            keys.append(k)
    return tuple(keys)


def _attach_chunks(
    kg: KGMemory, raw_evidence: dict[str, tuple[str, str, int, int, str | None]], run_ids: str
) -> dict[str, EvidenceInfo]:
    """Evidence -> the chunk of the same Source that holds it; smallest (start, chunk_id) wins."""
    by_source: dict[str, list[ChunkInfo]] = {}
    for c in kg.chunk.values():
        by_source.setdefault(c.source_id, []).append(c)
    for chunks in by_source.values():
        chunks.sort(key=lambda c: (c.start, c.chunk_id))
    attached: dict[str, EvidenceInfo] = {}
    missing: list[str] = []
    for evidence_id in sorted(raw_evidence):
        text, source_id, start, end, stored = raw_evidence[evidence_id]
        cands = [c for c in by_source.get(source_id, []) if c.start <= start and end <= c.end]
        if not cands:
            missing.append(evidence_id)
            continue
        chunk_id = cands[0].chunk_id
        if stored is not None:
            if stored not in {c.chunk_id for c in cands}:
                raise OnlineStop(
                    "ARTIFACT_CONFLICT",
                    f"Evidence {evidence_id} ghi chunk_id={stored} nhưng chunk đó không chứa "
                    f"câu bằng chứng (artifact {run_ids})",
                )
            chunk_id = stored
        attached[evidence_id] = EvidenceInfo(evidence_id, text, source_id, start, end, chunk_id)
    if missing:
        raise OnlineStop(
            "CHUNK_MISSING",
            f"{len(missing)}/{len(raw_evidence)} Evidence không nằm trọn trong chunk nào của cùng "
            f"Source (ví dụ {missing[0]})\n→ kiểm tra K2/K5 của artifact {run_ids}",
        )
    return attached


def build_kg_memory(artifacts: list[Artifact]) -> KGMemory:
    kg = KGMemory()
    run_ids = ", ".join(str(a.graph.get("run_id")) for a in artifacts)
    raw_evidence: dict[str, tuple[str, str, int, int, str | None]] = {}
    source_text: dict[str, str] = {}
    for artifact in artifacts:
        for s in artifact.sources:
            _merge(kg.source, s.source_id, SourceInfo(s.source_id, s.title, s.text), "Source")
            _merge(source_text, s.source_id, s.text, "Source")
        for ch in artifact.chunks:
            text = source_text.get(ch.source_id, "")[ch.start : ch.end]
            if ch.text != text:
                raise OnlineStop(
                    "ARTIFACT_CONFLICT",
                    f"chunk {ch.chunk_id}: chunk.text khác source.text[start:end] "
                    f"(artifact {artifact.graph.get('run_id')})",
                )
            info = ChunkInfo(ch.chunk_id, ch.source_id, ch.start, ch.end, text)
            _merge(kg.chunk, ch.chunk_id, info, "Chunk")
        for e in artifact.entities:
            info = EntityInfo(
                entity_id=e.entity_id,
                canonical_name=e.canonical_name,
                name_key=e.name_key,
                aliases=tuple(e.aliases),
                alias_keys=_alias_keys(e.aliases),
                is_value=e.is_value,
                normalized_value=e.normalized_value,
            )
            _merge(kg.entity, e.entity_id, info, "Entity")
        for ev in artifact.evidence:
            stored = getattr(ev, "chunk_id", None)
            row = (ev.text, ev.source_id, ev.start, ev.end, stored)
            _merge(raw_evidence, ev.evidence_id, row, "Evidence")
        for edge in artifact.synonym_edges:
            info = SynonymInfo(edge.synonym_id, edge.entity_id_a, edge.entity_id_b, edge.weight)
            _merge(kg.synonym, edge.synonym_id, info, "SynonymEdge")
    kg.evidence = _attach_chunks(kg, raw_evidence, run_ids)
    diff = 0
    for artifact in artifacts:
        for c in artifact.claims:
            primary = min(
                c.evidence_ids,
                key=lambda i: (kg.evidence[i].source_id, kg.evidence[i].start, i),
            )
            diff += int(primary != c.evidence_ids[0])
            info = ClaimInfo(
                claim_id=c.claim_id,
                subject=c.subject_entity_id,
                object=c.object_entity_id,
                predicate=c.predicate,
                predicate_key=c.predicate_key,
                negated=is_negated(c.predicate_key),
                evidence_id=primary,
                evidence_ids=tuple(c.evidence_ids),
                chunk_ids=tuple(c.chunk_ids),
            )
            _merge(kg.claim, c.claim_id, info, "Claim")
    if diff:
        kg.warnings.append(f"PRIMARY_EVIDENCE_DIFF: {diff} Claim")
    for c in kg.claim.values():
        kg.out.setdefault(c.subject, []).append((c.claim_id, c.object))
        kg.in_.setdefault(c.object, []).append((c.claim_id, c.subject))
    for s in kg.synonym.values():  # undirected in memory: both directions
        kg.syn.setdefault(s.entity_a, []).append((s.entity_b, s.weight, s.synonym_id))
        kg.syn.setdefault(s.entity_b, []).append((s.entity_a, s.weight, s.synonym_id))
    for e in kg.entity.values():
        kg.by_name_key.setdefault(e.name_key, []).append(e.entity_id)
        for key in e.alias_keys:
            kg.by_alias_key.setdefault(key, []).append(e.entity_id)
        if e.is_value and e.normalized_value is not None:
            kg.by_value.setdefault(e.normalized_value, []).append(e.entity_id)
    for table in (kg.out, kg.in_):
        for values in table.values():
            values.sort()
    for values in kg.syn.values():
        values.sort(key=lambda item: (item[0], item[2]))
    for c in sorted(kg.chunk.values(), key=lambda c: (c.source_id, c.start, c.chunk_id)):
        kg.source_chunks.setdefault(c.source_id, []).append(c.chunk_id)
    for s in kg.source.values():
        key = name_key(strip_paren(s.title))
        if key:
            kg.by_title_key.setdefault(key, []).append(s.source_id)
    for table in (kg.by_name_key, kg.by_alias_key, kg.by_value, kg.by_title_key):
        for key in table:
            table[key] = sorted(set(table[key]))
    if any(not s.title for s in kg.source.values()):
        kg.warnings.append(
            f"EMPTY_TITLE: {sum(1 for s in kg.source.values() if not s.title)} Source"
        )
    return kg
