"""K2: sentence splitting + semantic chunking, the only chunking method (D-K2-6).

Ported from TuanHV ``ingestion/chunking.py::semantic_chunks``: adjacent-sentence cosine with a
fixed threshold, a minimum and a maximum length, exact source offsets. A chunk is cut before a
sentence when the chunk already has >= ``min_chars`` and cos(previous, next) < ``cosine_threshold``,
or when adding the sentence would exceed ``max_chars``. Cuts fall only between sentences, because
K4.5 locates evidence by sentence. C1-C3 were removed (D-K2-5); the E1 modes ``paragraph``,
``sentence`` and ``fixed_tokens`` were removed (D-K2-6).
"""

from __future__ import annotations

from dataclasses import dataclass, field
from itertools import pairwise

import numpy as np

from scigraph import ids
from scigraph.config import ChunkingSection, EmbeddingSection
from scigraph.embed.encoder import Encoder
from scigraph.models import Chunk, ErrorRecord, Sentence, Source
from scigraph.text.sentences import byte_bounded_spans, split_sentences


@dataclass
class ChunkingResult:
    sentences: list[Sentence]
    chunks: list[Chunk]
    stats: dict[str, object]
    errors: list[ErrorRecord] = field(default_factory=list)


def chunker_version(chunking: ChunkingSection, embedding: EmbeddingSection) -> str:
    c = chunking
    return (
        f"semantic:{embedding.model}:{embedding.revision[:8]}"
        f":t{c.cosine_threshold:g}:min{c.min_chars}:max{c.max_chars}"
    )


def split_corpus_sentences(
    sources: list[Source], *, max_sentence_bytes: int | None = None
) -> list[Sentence]:
    sentences: list[Sentence] = []
    for source in sources:
        spans: list[tuple[int, int]] = []
        for start, end in split_sentences(source.text):
            segment = source.text[start:end]
            if max_sentence_bytes is not None and _is_decoration(segment):
                continue
            if max_sentence_bytes is not None and len(segment.encode("utf-8")) > max_sentence_bytes:
                spans.extend(
                    (start + left, start + right)
                    for left, right in byte_bounded_spans(segment, max_sentence_bytes)
                )
            else:
                spans.append((start, end))
        for index, (start, end) in enumerate(spans):
            sentences.append(
                Sentence(
                    sentence_id=ids.sentence_id(source.source_id, start, end),
                    source_id=source.source_id,
                    index=index,
                    start=start,
                    end=end,
                    text=source.text[start:end],
                )
            )
    return sentences


def _is_decoration(text: str) -> bool:
    stripped = text.strip()
    return len(stripped) >= 16 and all(character in "-|=_+—─" for character in stripped)


def embed_sentences(sentences: list[Sentence], encoder: Encoder) -> np.ndarray:
    """One encode call for the whole corpus (spec K2.2)."""
    return encoder.encode([s.text for s in sentences])


def chunk_corpus(
    sources: list[Source],
    sentences: list[Sentence],
    vectors: np.ndarray,
    chunking: ChunkingSection,
    embedding: EmbeddingSection,
) -> ChunkingResult:
    """``vectors``: one normalized BGE vector per sentence, in the order of ``sentences``."""
    version = chunker_version(chunking, embedding)
    threshold = float(chunking.cosine_threshold)
    by_source: dict[str, list[int]] = {}
    for row, sentence in enumerate(sentences):
        by_source.setdefault(sentence.source_id, []).append(row)
    chunks: list[Chunk] = []
    errors: list[ErrorRecord] = []
    per_source: list[dict[str, object]] = []
    for source in sources:
        rows = by_source.get(source.source_id, [])
        if not rows:
            continue
        sims = [float(np.dot(vectors[a], vectors[b])) for a, b in pairwise(rows)]
        groups = _group(rows, sentences, sims, threshold, chunking, source, errors)
        source_chunks: list[Chunk] = []
        for group in groups:
            start, end = sentences[group[0]].start, sentences[group[-1]].end
            source_chunks.append(
                Chunk(
                    chunk_id=ids.chunk_id(source.source_id, start, end, version),
                    source_id=source.source_id,
                    start=start,
                    end=end,
                    sentence_ids=[sentences[r].sentence_id for r in group],
                    chunker_version=version,
                    text=source.text[start:end],
                )
            )
        chunks.extend(source_chunks)
        per_source.append(
            {
                "source_id": source.source_id,
                "sentences": len(rows),
                "chars": len(source.text),
                "chunks": len(source_chunks),
                "chunk_chars": [c.end - c.start for c in source_chunks],
                "threshold": round(threshold, 6),
            }
        )
    stats = chunk_statistics(per_source, version)
    return ChunkingResult(sentences=sentences, chunks=chunks, stats=stats, errors=errors)


def _group(
    rows: list[int],
    sentences: list[Sentence],
    sims: list[float],
    threshold: float,
    chunking: ChunkingSection,
    source: Source,
    errors: list[ErrorRecord],
) -> list[list[int]]:
    groups: list[list[int]] = []
    current = [rows[0]]
    for i in range(1, len(rows)):
        row = rows[i]
        cur_len = sentences[current[-1]].end - sentences[current[0]].start
        next_len = sentences[row].end - sentences[current[0]].start
        cos = sims[i - 1]
        if next_len > chunking.max_chars or (cur_len >= chunking.min_chars and cos < threshold):
            groups.append(current)
            current = [row]
        else:
            current.append(row)
    groups.append(current)
    for group in groups:
        length = sentences[group[-1]].end - sentences[group[0]].start
        if len(group) == 1 and length > chunking.max_chars:
            errors.append(
                ErrorRecord(
                    stage="k2_chunking",
                    code="SENTENCE_EXCEEDS_MAX_CHARS",
                    level="warning",
                    message=f"sentence of {length} chars kept as its own chunk",
                    source_id=source.source_id,
                    ref_id=sentences[group[0]].sentence_id,
                )
            )
    return groups


def _distribution(values: list[int] | list[float]) -> dict[str, float]:
    if not values:
        return {k: 0.0 for k in ("min", "p25", "median", "p75", "p95", "max", "mean")}
    array = np.asarray(values, dtype=np.float64)
    return {
        "min": float(array.min()),
        "p25": float(np.percentile(array, 25)),
        "median": float(np.percentile(array, 50)),
        "p75": float(np.percentile(array, 75)),
        "p95": float(np.percentile(array, 95)),
        "max": float(array.max()),
        "mean": float(array.mean()),
    }


def chunk_statistics(per_source: list[dict[str, object]], version: str) -> dict[str, object]:
    chunk_counts = [int(item["chunks"]) for item in per_source]  # type: ignore[call-overload]
    chunk_chars = [n for item in per_source for n in item["chunk_chars"]]  # type: ignore[attr-defined]
    total = sum(chunk_counts)
    return {
        "chunker_version": version,
        "sources": len(per_source),
        "chunks": total,
        "chunks_per_source_mean": total / len(per_source) if per_source else 0.0,
        "sources_with_2plus_chunks": sum(c >= 2 for c in chunk_counts),
        "share_sources_with_2plus_chunks": (
            sum(c >= 2 for c in chunk_counts) / len(per_source) if per_source else 0.0
        ),
        "chunk_chars": _distribution(chunk_chars),
        "per_source": per_source,
    }
