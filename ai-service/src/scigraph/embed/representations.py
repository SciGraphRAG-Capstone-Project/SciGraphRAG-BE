"""K7: texts of the four vector kinds and embedding reuse by input_hash (spec K7.1-K7.5).

The REUSED / STALE / GENERATED lifecycle is ported from TuanHV ``embeddings/lifecycle.py``.
"""

from __future__ import annotations

import json
from dataclasses import dataclass
from pathlib import Path

import numpy as np

from scigraph import ids
from scigraph.claims import is_negated
from scigraph.embed.encoder import Encoder
from scigraph.models import Chunk, Claim, Embedding, Entity, Evidence, Sentence, Source

PROFILE_VERSION = "entity-profile-v3"
NAME_VERSION = "entity-name-v1"
TRIPLE_VERSION = "triple-context-v2"
REPRESENTATION_VERSIONS = {  # the three kinds the Online flow reads
    "entity_profile": PROFILE_VERSION,
    "entity_name": NAME_VERSION,
    "triple_context": TRIPLE_VERSION,
}


def chunk_version(mode: str) -> str:
    return f"chunk-text-v1-{mode}"


def _line(label: str, value: str) -> str:
    return f"{label}: {value}" if value else f"{label}:"


def fact_text(claim: Claim, entities: dict[str, Entity]) -> str:
    subject = entities[claim.subject_entity_id].canonical_name
    obj = entities[claim.object_entity_id].canonical_name
    # Profiles store one fact per line. PDF-derived names and model predicates can
    # contain newlines, which otherwise create stray lines that fail V11 validation.
    return " ".join(f"{subject} {claim.predicate} {obj}".split())


def select_facts(
    entity_id: str, claims: list[Claim], evidence: dict[str, Evidence], max_facts: int
) -> list[Claim]:
    """K7.1: claims of the entity without not / never / no; most evidence first, then the
    earliest evidence start, then claim_id."""
    candidates = [
        c
        for c in claims
        if entity_id in (c.subject_entity_id, c.object_entity_id)
        and not is_negated(c.predicate_key)
    ]
    candidates.sort(
        key=lambda c: (
            -len(c.evidence_ids),
            min(evidence[e].start for e in c.evidence_ids),
            c.claim_id,
        )
    )
    return candidates[:max_facts]


def profile_text(entity: Entity, facts: list[Claim], entities: dict[str, Entity]) -> str:
    lines = [
        "[ENTITY_PROFILE v3]",
        _line("name", entity.canonical_name),
        _line("aliases", "; ".join(entity.aliases)),
        "facts:",
        *[f"- {fact_text(c, entities)}" for c in facts],
    ]
    return "\n".join(lines)


def name_text(entity: Entity) -> str:
    """K7.2: ``{canonical_name}; {alias 1}; {alias 2} ...``."""
    return "; ".join([entity.canonical_name, *entity.aliases])


def triple_context_text(
    claim: Claim, entities: dict[str, Entity], evidence: dict[str, Evidence]
) -> str:
    return "\n".join(
        [
            "[TRIPLE_CONTEXT v2]",
            _line("subject", entities[claim.subject_entity_id].canonical_name),
            _line("predicate", claim.predicate),
            _line("predicate_key", claim.predicate_key),
            _line("object", entities[claim.object_entity_id].canonical_name),
            _line("llm_quote", claim.llm_quotes[0] if claim.llm_quotes else ""),
            _line("evidence", evidence[claim.evidence_ids[0]].text),
        ]
    )


@dataclass(frozen=True)
class RepItem:
    owner_id: str
    kind: str
    version: str
    text: str
    # window_mean chunks only: the window texts to embed and average
    windows: tuple[str, ...] | None = None


def chunk_windows(
    chunk: Chunk,
    sentences: dict[str, Sentence],
    source: Source,
    encoder: Encoder,
    max_tokens: int,
) -> tuple[str, ...]:
    """K7.4 window_mean: consecutive sentence windows of at most max_tokens tokens each."""
    rows = [sentences[sid] for sid in chunk.sentence_ids]
    windows: list[list[Sentence]] = []
    current = [rows[0]]
    for sentence in rows[1:]:
        candidate = current + [sentence]
        text = source.text[candidate[0].start : candidate[-1].end]
        if encoder.count_tokens([text])[0] <= max_tokens:
            current = candidate
        else:
            windows.append(current)
            current = [sentence]
    windows.append(current)
    return tuple(source.text[w[0].start : w[-1].end] for w in windows)


def representation_items(
    entities: list[Entity],
    claims: list[Claim],
    evidence: dict[str, Evidence],
    chunks: list[Chunk],
    *,
    max_facts: int,
    chunk_embed_mode: str = "truncate",
    sentences: list[Sentence] | None = None,
    sources: list[Source] | None = None,
    encoder: Encoder | None = None,
    max_tokens: int = 512,
) -> list[RepItem]:
    """Order: entity profiles, entity names, triple contexts, chunks (the order of spec 4.2)."""
    by_id = {e.entity_id: e for e in entities}
    items = [
        RepItem(
            e.entity_id,
            "entity_profile",
            PROFILE_VERSION,
            profile_text(e, select_facts(e.entity_id, claims, evidence, max_facts), by_id),
        )
        for e in entities
    ]
    items += [RepItem(e.entity_id, "entity_name", NAME_VERSION, name_text(e)) for e in entities]
    items += [
        RepItem(
            c.claim_id, "triple_context", TRIPLE_VERSION, triple_context_text(c, by_id, evidence)
        )
        for c in claims
    ]
    version = chunk_version(chunk_embed_mode)
    if chunk_embed_mode == "window_mean":
        if sentences is None or sources is None or encoder is None:
            raise ValueError("window_mean needs sentences, sources and the encoder")
        sentence_by_id = {s.sentence_id: s for s in sentences}
        source_by_id = {s.source_id: s for s in sources}
        items += [
            RepItem(
                c.chunk_id,
                "chunk_text",
                version,
                c.text,
                chunk_windows(c, sentence_by_id, source_by_id[c.source_id], encoder, max_tokens),
            )
            for c in chunks
        ]
    else:
        items += [RepItem(c.chunk_id, "chunk_text", version, c.text) for c in chunks]
    return items


@dataclass
class EmbeddingSet:
    records: list[Embedding]  # active records first (row i = vectors[i]), STALE records after
    vectors: np.ndarray

    def active(self) -> list[Embedding]:
        return [r for r in self.records if r.status != "STALE"]

    def index_rows(self) -> list[dict]:
        rows = []
        for i, record in enumerate(self.records):
            rows.append({**record.model_dump(), "row": i if record.status != "STALE" else None})
        return rows


def load_previous(output_dir: Path) -> dict[tuple[str, str], tuple[Embedding, np.ndarray]]:
    index_path = output_dir / "embeddings_index.jsonl"
    vectors_path = output_dir / "embeddings.npy"
    if not index_path.is_file() or not vectors_path.is_file():
        return {}
    vectors = np.load(vectors_path)
    previous: dict[tuple[str, str], tuple[Embedding, np.ndarray]] = {}
    for line in index_path.read_text(encoding="utf-8").splitlines():
        if not line.strip():
            continue
        row = json.loads(line)
        position = row.pop("row")
        try:
            record = Embedding(**row)
        except ValueError:  # an index written before 19/11/2026: nothing to reuse
            return {}
        if record.status != "STALE" and position is not None and position < len(vectors):
            previous[(record.owner_id, record.kind)] = (record, vectors[position])
    return previous


def _normalized_mean(vectors: np.ndarray) -> np.ndarray:
    mean = vectors.astype(np.float64).mean(axis=0)
    norm = np.linalg.norm(mean)
    return (mean / norm if norm else mean).astype(np.float32)


def build_embeddings(
    items: list[RepItem],
    encoder: Encoder,
    previous: dict[tuple[str, str], tuple[Embedding, np.ndarray]] | None = None,
    *,
    max_tokens: int = 512,
) -> EmbeddingSet:
    """K7.5: REUSED when owner, kind, model, revision, version and input_hash match; otherwise
    the old record turns STALE and a new vector is GENERATED."""
    previous = previous or {}
    active: list[Embedding] = []
    stale: list[Embedding] = []
    vectors = np.zeros((len(items), encoder.dimension), dtype=np.float32)
    to_embed: list[int] = []
    for position, item in enumerate(items):
        input_hash = ids.sha256_text(item.text)
        old = previous.get((item.owner_id, item.kind))
        if old is not None:
            record, vector = old
            if (
                record.model,
                record.revision,
                record.representation_version,
                record.input_hash,
            ) == (
                encoder.model_id,
                encoder.revision,
                item.version,
                input_hash,
            ):
                active.append(record.model_copy(update={"status": "REUSED"}))
                vectors[position] = vector
                continue
            stale.append(record.model_copy(update={"status": "STALE"}))
        to_embed.append(position)
        active.append(None)  # type: ignore[arg-type]  # filled below
    plain = [p for p in to_embed if items[p].windows is None]
    windowed = [p for p in to_embed if items[p].windows is not None]
    truncated: dict[int, bool] = {}
    if plain:
        texts = [items[p].text for p in plain]
        for p, vector, count in zip(
            plain, encoder.encode(texts), encoder.count_tokens(texts), strict=True
        ):
            vectors[p] = vector
            truncated[p] = count > max_tokens
    for p in windowed:
        windows = list(items[p].windows or ())
        vectors[p] = _normalized_mean(encoder.encode(windows))
        truncated[p] = any(n > max_tokens for n in encoder.count_tokens(windows))
    for p in to_embed:
        item = items[p]
        input_hash = ids.sha256_text(item.text)
        active[p] = Embedding(
            embedding_id=ids.embedding_id(
                item.owner_id,
                item.kind,
                encoder.model_id,
                encoder.revision,
                item.version,
                input_hash,
            ),
            owner_id=item.owner_id,
            kind=item.kind,  # type: ignore[arg-type]
            model=encoder.model_id,
            revision=encoder.revision,
            representation_version=item.version,
            input_hash=input_hash,
            text=item.text,
            dimension=encoder.dimension,
            truncated=truncated[p],
            status="GENERATED",
        )
    return EmbeddingSet(records=active + stale, vectors=vectors)
