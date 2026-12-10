"""E0 statistics (spec 9.1): source lengths and pure semantic chunking (no LLM)."""

from __future__ import annotations

from pathlib import Path
from typing import Any

from scigraph.config import Config
from scigraph.embed.encoder import Encoder
from scigraph.io.artifact import write_json_atomic
from scigraph.io.datasets import load_dataset
from scigraph.text.chunking import (
    _distribution,
    chunk_corpus,
    embed_sentences,
    split_corpus_sentences,
)


def _load(config: Config):
    return load_dataset(
        Path(config.data.path),
        config.data.dataset,
        start_index=config.data.start_index,
        limit=config.data.limit,
    )


def run_e0(
    config: Config,
    *,
    encoder: Encoder,
    out_path: Path,
) -> dict[str, Any]:
    load = _load(config)
    sentences = split_corpus_sentences(load.sources)
    vectors = embed_sentences(sentences, encoder)
    per_source_sentences: dict[str, int] = {}
    for sentence in sentences:
        per_source_sentences[sentence.source_id] = (
            per_source_sentences.get(sentence.source_id, 0) + 1
        )
    max_tokens = config.embedding.max_tokens
    report: dict[str, Any] = {
        "dataset": config.data.dataset,
        "path": config.data.path,
        "start_index": config.data.start_index,
        "limit": config.data.limit,
        "records": load.records_read,
        "sources": len(load.sources),
        "sentences": len(sentences),
        "source_chars": _distribution([len(s.text) for s in load.sources]),
        "source_sentences": _distribution(
            [per_source_sentences.get(s.source_id, 0) for s in load.sources]
        ),
        "embedding": {
            "model": encoder.model_id,
            "revision": encoder.revision,
            "max_tokens": max_tokens,
        },
    }
    result = chunk_corpus(load.sources, sentences, vectors, config.chunking, config.embedding)
    stats = dict(result.stats)
    stats.pop("per_source")
    tokens = encoder.count_tokens([c.text for c in result.chunks])
    over = sum(n > max_tokens for n in tokens)
    report["chunking"] = {
        **stats,
        "chunk_tokens": _distribution(tokens),
        "chunks_over_max_tokens": over,
        "share_chunks_over_max_tokens": over / len(tokens) if tokens else 0.0,
        "warnings": len(result.errors),
    }
    write_json_atomic(out_path, report, pretty=True)
    return report
