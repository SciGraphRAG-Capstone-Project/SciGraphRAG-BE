"""K8: atomic artifact writing, reading back, and checks V01-V14 (spec K8.1, K8.2).

Atomic writes are ported from TuanHV ``_write_text_atomic`` (now with fsync).
"""

from __future__ import annotations

import io
import json
from collections import Counter
from collections.abc import Iterable
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import numpy as np
from pydantic import ValidationError

from scigraph import ids
from scigraph.claims import is_negated
from scigraph.embed.representations import fact_text
from scigraph.extract.evidence import (
    PRONOUN_REJECTIONS,
    Endpoint,
    EvidenceError,
    evidence_sentences,
    word_pattern,
)
from scigraph.extract.openie import first_name
from scigraph.ids import canonical_json
from scigraph.io.atomic import write_bytes_atomic, write_text_atomic
from scigraph.io.datasets import GOLD_FIELDS
from scigraph.models import (
    EMBEDDING_KINDS,
    RESOLUTION_RULES,
    SYNONYM_FILTER_REASONS,
    Chunk,
    Claim,
    Embedding,
    Entity,
    ErrorRecord,
    Evidence,
    Mention,
    RawRelation,
    ResolutionEvent,
    Sentence,
    Source,
    SynonymEdge,
    SynonymEvent,
)
from scigraph.resolve import (
    SHORT_NAME_AMBIGUOUS,
    contains_tokens,
    name_tokens,
    short_name_full_names,
    strip_paren,
    title_matches,
)
from scigraph.text.normalize import collapse_spaces, name_key

SCHEMA_VERSION = "scigraph-kg-v3"
NEW_SUMMARY_KEYS = frozenset(
    {"TITLE_ALIAS", "TITLE_NAME_ALIAS", "filtered_value_like", "filtered_number_mismatch"}
)
GRAPH_FILE = "extracted_graph.json"
FILES = {
    "run_config": "run_config.json",
    "graph": GRAPH_FILE,
    "resolution_events": "resolution_events.jsonl",
    "llm_outputs": "llm_outputs.jsonl",
    "chunk_stats": "chunk_stats.json",
    "embeddings": "embeddings.npy",
    "embeddings_index": "embeddings_index.jsonl",
    "questions": "questions.jsonl",
    "gold": "gold.evaluation-only.jsonl",
}
# V14: fields of earlier designs (12/11 types, cues, titles; 19/11 chains, pronoun records)
# that no record may carry any more.
FORBIDDEN_FIELDS = frozenset(
    {
        "free_type",
        "free_types",
        "entity_type",
        "cue",
        "is_title_of",
        "coref_chain_id",
        "coref_chain_ids",
        "pronoun_id",
        "pronoun_ids",
    }
)
DEFAULT_DIMENSION = 768


# --- atomic writes ---------------------------------------------------------------------------
def write_json_atomic(path: Path, value: Any, *, pretty: bool = False) -> None:
    if pretty:
        text = json.dumps(value, ensure_ascii=False, sort_keys=True, indent=2) + "\n"
    else:
        text = canonical_json(value) + "\n"
    write_text_atomic(path, text)


def write_jsonl_atomic(path: Path, rows: Iterable[Any]) -> None:
    write_text_atomic(path, "".join(canonical_json(row) + "\n" for row in rows))


def write_npy_atomic(path: Path, array: np.ndarray) -> None:
    buffer = io.BytesIO()
    np.save(buffer, array, allow_pickle=False)
    write_bytes_atomic(path, buffer.getvalue())


def read_jsonl(path: Path) -> list[Any]:
    with path.open(encoding="utf-8") as stream:
        return [json.loads(line) for line in stream if line.strip()]


# --- in-memory artifact ----------------------------------------------------------------------
@dataclass
class Artifact:
    directory: Path
    run_config: dict[str, Any]
    graph: dict[str, Any]
    sources: list[Source]
    sentences: list[Sentence]
    chunks: list[Chunk]
    mentions: list[Mention]
    raw_relations: list[RawRelation]
    evidence: list[Evidence]
    entities: list[Entity]
    synonym_edges: list[SynonymEdge]
    claims: list[Claim]
    errors: list[ErrorRecord]
    resolution_events: list[ResolutionEvent]
    synonym_events: list[SynonymEvent]
    embeddings: list[Embedding]
    embedding_rows: list[int | None]
    vectors: np.ndarray
    sha256: str = ""

    @property
    def summaries(self) -> dict[str, Any]:
        return self.graph["summaries"]

    def vector_of(self, owner_id: str, kind: str) -> np.ndarray | None:
        for record, row in zip(self.embeddings, self.embedding_rows, strict=True):
            if record.owner_id == owner_id and record.kind == kind and row is not None:
                return self.vectors[row]
        return None

    def active_texts(self) -> dict[tuple[str, str], str]:
        return {(e.owner_id, e.kind): e.text for e in self.embeddings if e.status != "STALE"}


@dataclass
class ValidationIssue:
    code: str
    message: str
    ref_id: str | None = None

    def __str__(self) -> str:
        return f"{self.code} {self.ref_id or '-'}: {self.message}"


class ArtifactInvalid(Exception):
    def __init__(self, issues: list[ValidationIssue]) -> None:
        self.issues = issues
        head = "; ".join(str(i) for i in issues[:5])
        super().__init__(f"{len(issues)} artifact check failure(s): {head}")


GRAPH_LISTS: dict[str, type] = {
    "sources": Source,
    "sentences": Sentence,
    "chunks": Chunk,
    "mentions": Mention,
    "raw_relations": RawRelation,
    "evidence": Evidence,
    "entities": Entity,
    "synonym_edges": SynonymEdge,
    "claims": Claim,
    "errors": ErrorRecord,
}
COUNTED = (
    "sources",
    "chunks",
    "mentions",
    "raw_relations",
    "evidence",
    "entities",
    "synonym_edges",
    "claims",
)


# --- summaries -------------------------------------------------------------------------------
def compute_summaries(
    lists: dict[str, list[Any]],
    resolution_events: list[ResolutionEvent],
    synonym_events: list[SynonymEvent],
    embeddings: list[Embedding],
    llm_summary: dict[str, Any],
) -> dict[str, Any]:
    """K8.1 ``summaries`` (``embeddings``: active records only)."""
    relations: list[RawRelation] = lists["raw_relations"]
    error_codes = Counter(e.code for e in lists["errors"])
    pronoun = {
        "relations_with_pronoun": sum(
            r.subject_pronoun is not None or r.object_pronoun is not None for r in relations
        ),
        "pronoun_to_candidate": sum(
            r.subject_from_candidate or r.object_from_candidate for r in relations
        ),
        "pronoun_to_first_name": sum(
            r.subject_is_first_name or r.object_is_first_name for r in relations
        ),
        **{key: error_codes.get(code, 0) for code, key in PRONOUN_REJECTIONS.items()},
    }
    synonym = {"linked": 0, **{f"filtered_{reason}": 0 for reason in SYNONYM_FILTER_REASONS}}
    for event in synonym_events:
        synonym["linked" if event.decision == "LINK" else f"filtered_{event.filter_reason}"] += 1
    resolution = {rule: 0 for rule in RESOLUTION_RULES}
    resolution[SHORT_NAME_AMBIGUOUS] = 0
    for event in resolution_events:
        resolution[event.rule] += 1
        if event.reason == SHORT_NAME_AMBIGUOUS:
            resolution[SHORT_NAME_AMBIGUOUS] += 1
    embedding = {kind: 0 for kind in EMBEDDING_KINDS}
    embedding["chunk_truncated"] = 0
    for record in embeddings:
        embedding[record.kind] += 1
        if record.kind == "chunk_text" and record.truncated:
            embedding["chunk_truncated"] += 1
    return {
        "counts": {name: len(lists[name]) for name in COUNTED},
        "pronoun_summary": pronoun,
        "resolution_summary": resolution,
        "synonym_summary": synonym,
        "embedding_summary": embedding,
        "llm_summary": llm_summary,
        "errors_by_code": dict(sorted(error_codes.items())),
    }


# --- reading ---------------------------------------------------------------------------------
def _scan_keys(value: Any, path: str, names: frozenset[str], found: list[str]) -> None:
    if isinstance(value, dict):
        for key, item in value.items():
            if key in names:
                found.append(f"{path}.{key}")
            _scan_keys(item, f"{path}.{key}", names, found)
    elif isinstance(value, list):
        for index, item in enumerate(value):
            _scan_keys(item, f"{path}[{index}]", names, found)


def load_artifact(directory: Path, *, validate: bool = True) -> Artifact:
    """Read every artifact file; raise ArtifactInvalid if any check V01-V14 fails."""
    directory = Path(directory)
    raw_bytes = (directory / GRAPH_FILE).read_bytes()
    graph = json.loads(raw_bytes)
    run_config = json.loads((directory / FILES["run_config"]).read_text(encoding="utf-8"))
    resolution_rows = read_jsonl(directory / FILES["resolution_events"])
    index_rows = read_jsonl(directory / FILES["embeddings_index"])
    issues: list[ValidationIssue] = []
    for names, what in ((GOLD_FIELDS, "gold-derived"), (FORBIDDEN_FIELDS, "removed")):
        found: list[str] = []
        for value, path in (
            (graph, "graph"),
            (resolution_rows, "resolution_events"),
            (index_rows, "embeddings_index"),
        ):
            _scan_keys(value, path, names, found)
        issues += [ValidationIssue("V14", f"{what} field in a K2-K8 record", f) for f in found]
    parsed: dict[str, list[Any]] = {}
    try:
        for name, model in GRAPH_LISTS.items():
            parsed[name] = [model(**row) for row in graph.get(name, [])]
        resolution_events = [
            ResolutionEvent(**{k: v for k, v in r.items() if k != "event_type"})
            for r in resolution_rows
            if r.get("event_type") == "resolution"
        ]
        synonym_events = [
            SynonymEvent(**{k: v for k, v in r.items() if k != "event_type"})
            for r in resolution_rows
            if r.get("event_type") == "synonym"
        ]
        rows = [r.pop("row") for r in index_rows]
        embeddings = [Embedding(**r) for r in index_rows]
    except (ValidationError, TypeError, KeyError) as exc:
        issues.append(ValidationIssue("V00", f"record does not match its schema: {exc}"[:500]))
        raise ArtifactInvalid(issues) from exc
    vectors_path = directory / FILES["embeddings"]
    vectors = np.load(vectors_path) if vectors_path.is_file() else np.zeros((0, 0), np.float32)
    artifact = Artifact(
        directory=directory,
        run_config=run_config,
        graph=graph,
        resolution_events=resolution_events,
        synonym_events=synonym_events,
        embeddings=embeddings,
        embedding_rows=rows,
        vectors=vectors,
        sha256=ids.sha256_bytes(raw_bytes),
        **parsed,
    )
    if validate:
        issues += validate_artifact(artifact)
    if validate and issues:
        raise ArtifactInvalid(issues)
    return artifact


# --- checks ----------------------------------------------------------------------------------
def validate_artifact(a: Artifact) -> list[ValidationIssue]:  # noqa: C901 - one check per block
    issues: list[ValidationIssue] = []

    def fail(code: str, message: str, ref: str | None = None) -> None:
        issues.append(ValidationIssue(code, message, ref))

    source = {s.source_id: s for s in a.sources}
    sentence_ids = {s.sentence_id for s in a.sentences}
    chunk = {c.chunk_id: c for c in a.chunks}
    mention = {m.mention_id: m for m in a.mentions}
    entity = {e.entity_id: e for e in a.entities}
    evidence = {e.evidence_id: e for e in a.evidence}
    relation = {r.raw_relation_key: r for r in a.raw_relations}
    claim_ids = {c.claim_id for c in a.claims}
    sentence = {s.sentence_id: s for s in a.sentences}
    mentions_of_source: dict[str, list[Mention]] = {}
    for m in a.mentions:
        mentions_of_source.setdefault(m.source_id, []).append(m)

    # V01 chunk and sentence text equal their source slice
    for item in [*a.chunks, *a.sentences]:
        src = source.get(item.source_id)
        if src is not None and src.text[item.start : item.end] != item.text:
            ref = getattr(item, "chunk_id", None) or getattr(item, "sentence_id", None)
            fail("V01", "text differs from source slice", ref)
    # V02 mention surface equals its source slice
    for m in a.mentions:
        src = source.get(m.source_id)
        if src is not None and src.text[m.start : m.end] != m.surface_form:
            fail("V02", "surface_form differs from source slice", m.mention_id)
    # V03 evidence text and hash
    for e in a.evidence:
        src = source.get(e.source_id)
        if src is not None and (
            src.text[e.start : e.end] != e.text or ids.sha256_text(e.text) != e.text_sha256
        ):
            fail("V03", "evidence text or hash differs from source", e.evidence_id)

    # V04 references exist
    def ref(ok: bool, what: str, owner: str) -> None:
        if not ok:
            fail("V04", f"missing reference: {what}", owner)

    for s in a.sentences:
        ref(s.source_id in source, s.source_id, s.sentence_id)
    for c in a.chunks:
        ref(c.source_id in source, c.source_id, c.chunk_id)
        for sid in c.sentence_ids:
            ref(sid in sentence_ids, sid, c.chunk_id)
    for m in a.mentions:
        ref(m.source_id in source, m.source_id, m.mention_id)
        for cid in m.chunk_ids:
            ref(cid in chunk, cid, m.mention_id)
    for r in a.raw_relations:
        ref(r.chunk_id in chunk, r.chunk_id, r.raw_relation_key)
        ref(r.subject_mention_id in mention, r.subject_mention_id, r.raw_relation_key)
        ref(r.object_mention_id in mention, r.object_mention_id, r.raw_relation_key)
        ref(r.evidence_id in evidence, r.evidence_id, r.raw_relation_key)
    for e in a.evidence:
        ref(e.source_id in source, e.source_id, e.evidence_id)
        for sid in e.sentence_ids:
            ref(sid in sentence_ids, sid, e.evidence_id)
    for e in a.entities:
        for mid in e.mention_ids:
            ref(mid in mention, mid, e.entity_id)
        for sid in e.source_ids:
            ref(sid in source, sid, e.entity_id)
    for edge in a.synonym_edges:
        ref(edge.entity_id_a in entity, edge.entity_id_a, edge.synonym_id)
        ref(edge.entity_id_b in entity, edge.entity_id_b, edge.synonym_id)
    for c in a.claims:
        ref(c.subject_entity_id in entity, c.subject_entity_id, c.claim_id)
        ref(c.object_entity_id in entity, c.object_entity_id, c.claim_id)
        for eid in c.evidence_ids:
            ref(eid in evidence, eid, c.claim_id)
        for key in c.raw_relation_keys:
            ref(key in relation, key, c.claim_id)
        for cid in c.chunk_ids:
            ref(cid in chunk, cid, c.claim_id)
    for ev in a.resolution_events:
        ref(ev.mention_id in mention, ev.mention_id, ev.event_id)
        ref(ev.selected_entity_id in entity, ev.selected_entity_id, ev.event_id)
    for sev in a.synonym_events:
        ref(sev.entity_id_a in entity, sev.entity_id_a, sev.synonym_id)
        ref(sev.entity_id_b in entity, sev.entity_id_b, sev.synonym_id)
    owners = {
        "entity_profile": entity.keys(),
        "entity_name": entity.keys(),
        "triple_context": claim_ids,
        "chunk_text": chunk.keys(),
    }
    for emb in a.embeddings:
        if emb.status != "STALE":
            ref(emb.owner_id in owners[emb.kind], emb.owner_id, emb.embedding_id)

    # V05 every ID can be recomputed from content
    def same(actual: str, expected: str) -> None:
        if actual != expected:
            fail("V05", f"ID does not match its content (expected {expected})", actual)

    for s in a.sources:
        same(s.source_id, ids.source_id(s.title, s.text))
        if s.text_sha256 != ids.sha256_text(s.text):
            fail("V05", "text_sha256 does not match text", s.source_id)
    for s in a.sentences:
        same(s.sentence_id, ids.sentence_id(s.source_id, s.start, s.end))
    for c in a.chunks:
        same(c.chunk_id, ids.chunk_id(c.source_id, c.start, c.end, c.chunker_version))
    for m in a.mentions:
        same(m.mention_id, ids.mention_id(m.source_id, m.start, m.end, m.surface_form))
    for r in a.raw_relations:
        same(r.raw_relation_key, ids.raw_relation_key(r.chunk_id, r.local_relation_id))
    for e in a.evidence:
        same(e.evidence_id, ids.evidence_id(e.source_id, e.start, e.end, e.text))
    for e in a.entities:
        if e.name_key != name_key(e.canonical_name):
            fail("V05", "name_key does not match canonical_name", e.entity_id)
        if e.is_value:
            same(e.entity_id, ids.value_entity_id(e.normalized_value or ""))
        elif e.mention_ids:
            same(e.entity_id, ids.entity_id(e.name_key, e.mention_ids[0]))
    for c in a.claims:
        same(c.claim_id, ids.claim_id(c.subject_entity_id, c.predicate_key, c.object_entity_id))
    for edge in a.synonym_edges:
        same(edge.synonym_id, ids.synonym_id(edge.entity_id_a, edge.entity_id_b))
        if not edge.entity_id_a < edge.entity_id_b:
            fail("V05", "synonym edge endpoints are not ordered a < b", edge.synonym_id)
    for ev in a.resolution_events:
        same(ev.event_id, ids.event_id(ev.mention_id, ev.rule, ev.selected_entity_id))
    for emb in a.embeddings:
        same(
            emb.embedding_id,
            ids.embedding_id(
                emb.owner_id,
                emb.kind,
                emb.model,
                emb.revision,
                emb.representation_version,
                emb.input_hash,
            ),
        )
        if emb.input_hash != ids.sha256_text(emb.text):
            fail("V05", "input_hash does not match text", emb.embedding_id)

    # V06 no self-loop claims
    for c in a.claims:
        if c.subject_entity_id == c.object_entity_id:
            fail("V06", "claim links an entity to itself", c.claim_id)
    # V07 synonym edges: LINK event with cos >= synonym_min_cos, no value entity
    min_cos = float(
        a.run_config.get("config", {}).get("resolution", {}).get("synonym_min_cos", 0.80)
    )
    links = {ev.synonym_id: ev for ev in a.synonym_events if ev.decision == "LINK"}
    for edge in a.synonym_edges:
        event = links.get(edge.synonym_id)
        if event is None:
            fail("V07", "synonym edge has no LINK event", edge.synonym_id)
        elif event.cos < min_cos or edge.weight < min_cos:
            fail("V07", f"synonym edge cos {event.cos} < {min_cos}", edge.synonym_id)
        for eid in (edge.entity_id_a, edge.entity_id_b):
            if eid in entity and entity[eid].is_value:
                fail("V07", "synonym edge touches a value entity", edge.synonym_id)
    # V08 an earlier-name endpoint (a...) has a pronoun and sits before the chunk, same source;
    # a "first name" endpoint is the name mention with the smallest start of the source (E8)
    for r in a.raw_relations:
        ch = chunk.get(r.chunk_id)
        for from_candidate, is_first, mid, pronoun in (
            (
                r.subject_from_candidate,
                r.subject_is_first_name,
                r.subject_mention_id,
                r.subject_pronoun,
            ),
            (
                r.object_from_candidate,
                r.object_is_first_name,
                r.object_mention_id,
                r.object_pronoun,
            ),
        ):
            m = mention.get(mid)
            if ch is None or m is None:
                continue
            if is_first:
                first = first_name(mentions_of_source.get(ch.source_id, []))
                if not from_candidate or first is None or first.mention_id != mid:
                    fail("V08", f"{mid} is not the first name of the page", r.raw_relation_key)
            if not from_candidate:
                continue
            if pronoun is None:
                fail("V08", "earlier-name endpoint without a pronoun", r.raw_relation_key)
            if m.source_id != ch.source_id or m.end > ch.start:
                fail("V08", f"earlier name {mid} is not before the chunk", r.raw_relation_key)
    # V09 EXACT_NAME merges have equal name_key; SHORT_NAME merges follow K5.4; TITLE_ALIAS K5.4b
    for ev in a.resolution_events:
        m = mention.get(ev.mention_id)
        chosen = entity.get(ev.selected_entity_id)
        if ev.rule == "EXACT_NAME":
            if m is None or chosen is None or name_key(m.surface_form) != chosen.name_key:
                fail("V09", "EXACT_NAME merge with different name_key", ev.event_id)
        elif ev.rule == "SHORT_NAME":
            found = (
                short_name_full_names(m, mentions_of_source.get(m.source_id, []))
                if m is not None
                else {}
            )
            if len(found) != 1 or chosen is None:
                fail("V09", f"SHORT_NAME merge with |F(x)| = {len(found)}", ev.event_id)
            elif next(iter(found.values())).mention_id not in chosen.mention_ids:
                fail("V09", "SHORT_NAME merge into an entity without the full name", ev.event_id)
        elif ev.rule == "TITLE_ALIAS":  # K5.4b: the page title is an alias of a matching entity
            src = source.get(m.source_id) if m is not None else None
            title = collapse_spaces(src.title) if src is not None else ""
            if (
                chosen is None
                or m is None
                or chosen.is_value
                or ev.mention_id not in chosen.mention_ids
                or not title_matches(chosen.canonical_name, strip_paren(title))
                or title not in (chosen.canonical_name, *chosen.aliases)
            ):
                fail("V09", "TITLE_ALIAS entity does not match the page title", ev.event_id)
        elif ev.rule == "TITLE_NAME_ALIAS":  # K5.4c: an alias that contains the canonical name
            own = name_tokens(chosen.canonical_name) if chosen is not None else []
            if (
                chosen is None
                or m is None
                or chosen.is_value
                or ev.mention_id not in chosen.mention_ids
                or not any(
                    contains_tokens(name_tokens(a), own) and name_key(a) != chosen.name_key
                    for a in chosen.aliases
                )
            ):
                fail("V09", "TITLE_NAME_ALIAS alias does not contain the entity name", ev.event_id)
    # V10 replaced endpoints: no value, pronoun in the chunk text, evidence as in K4.5
    for r in a.raw_relations:
        if r.subject_pronoun is None and r.object_pronoun is None:
            continue
        ch = chunk.get(r.chunk_id)
        subject, obj = mention.get(r.subject_mention_id), mention.get(r.object_mention_id)
        evd = evidence.get(r.evidence_id)
        if ch is None or subject is None or obj is None or evd is None:
            continue  # V04 reports it
        for m, pronoun in ((subject, r.subject_pronoun), (obj, r.object_pronoun)):
            if pronoun is None:
                continue
            if m.is_value:
                fail("V10", f"pronoun {pronoun!r} replaced by a value", r.raw_relation_key)
            if not word_pattern(pronoun).search(ch.text):
                fail("V10", f"pronoun {pronoun!r} is not in the chunk text", r.raw_relation_key)
        chunk_sentences = sorted(
            (sentence[sid] for sid in ch.sentence_ids if sid in sentence), key=lambda s: s.index
        )
        try:
            span = evidence_sentences(
                source[ch.source_id],
                chunk_sentences,
                Endpoint(subject.mention_id, subject.start, subject.end, r.subject_pronoun),
                Endpoint(obj.mention_id, obj.start, obj.end, r.object_pronoun),
            )
        except EvidenceError as exc:
            fail("V10", f"evidence cannot be recomputed: {exc}", r.raw_relation_key)
            continue
        if (span[0].start, span[-1].end) != (evd.start, evd.end):
            fail("V10", "evidence does not follow K4.5", r.raw_relation_key)
    # V11 entity profiles never use a negated claim (not / never / no in predicate_key)
    allowed: dict[str, set[str]] = {}
    for c in a.claims:
        if is_negated(c.predicate_key) or c.subject_entity_id not in entity:
            continue
        if c.object_entity_id not in entity:
            continue
        fact = fact_text(c, entity)
        for eid in (c.subject_entity_id, c.object_entity_id):
            allowed.setdefault(eid, set()).add(fact)
    for emb in a.embeddings:
        if emb.kind != "entity_profile" or emb.status == "STALE":
            continue
        lines = emb.text.split("\n")
        facts = lines[lines.index("facts:") + 1 :] if "facts:" in lines else []
        for line in facts:
            if not line.startswith("- ") or line[2:] not in allowed.get(emb.owner_id, set()):
                fail("V11", f"profile fact is not a non-negated claim: {line!r}", emb.owner_id)
    # V12 one active vector per owner and kind; chunk vectors embed the exact chunk text
    dimension = int((a.run_config.get("encoder") or {}).get("dimension") or DEFAULT_DIMENSION)
    active: dict[tuple[str, str], list[tuple[Embedding, int | None]]] = {}
    for emb, row in zip(a.embeddings, a.embedding_rows, strict=True):
        if emb.status != "STALE":
            active.setdefault((emb.owner_id, emb.kind), []).append((emb, row))
    expected = (
        [(c.chunk_id, "chunk_text") for c in a.chunks]
        + [(e.entity_id, "entity_profile") for e in a.entities]
        + [(e.entity_id, "entity_name") for e in a.entities]
        + [(c.claim_id, "triple_context") for c in a.claims]
    )
    width = int(a.vectors.shape[1]) if a.vectors.ndim == 2 else 0
    for owner, kind in expected:
        found = active.get((owner, kind), [])
        if len(found) != 1:
            fail("V12", f"{len(found)} active {kind} embeddings (expected 1)", owner)
            continue
        emb, row = found[0]
        if emb.dimension != dimension or width != dimension or row is None or row >= len(a.vectors):
            fail("V12", f"{kind} vector missing or not {dimension}-d", owner)
        if kind == "chunk_text" and emb.input_hash != ids.sha256_text(chunk[owner].text):
            fail("V12", "chunk_text input_hash differs from sha256(chunk.text)", owner)
    # V13 summaries equal recounts
    stored = a.graph.get("summaries") or {}
    lists = {name: getattr(a, name) for name in GRAPH_LISTS}
    recount = compute_summaries(
        lists,
        a.resolution_events,
        a.synonym_events,
        [e for e in a.embeddings if e.status != "STALE"],
        stored.get("llm_summary", {}),
    )
    for section, value in recount.items():
        old = stored.get(section)
        if isinstance(old, dict) and isinstance(value, dict):
            # Keys added on 27/11/2026 (O1: TITLE_ALIAS, filtered_value_like,
            # filtered_number_mismatch) are absent from older artifacts; they recount to 0 there.
            value = {k: v for k, v in value.items() if k in old or k not in NEW_SUMMARY_KEYS or v}
        if section != "llm_summary" and old != value:
            fail("V13", f"summaries.{section} {stored.get(section)} != recount {value}")
    return issues
