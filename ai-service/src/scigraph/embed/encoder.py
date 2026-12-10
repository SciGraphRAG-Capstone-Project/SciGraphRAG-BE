"""Text encoder protocol and the BGE (sentence-transformers) adapter with token counting."""

from __future__ import annotations

import importlib
from typing import Any, Protocol

import numpy as np


class Encoder(Protocol):
    model_id: str
    revision: str
    dimension: int

    def encode(self, texts: list[str]) -> np.ndarray:
        """Return a (len(texts), dimension) float32 array of L2-normalized vectors."""
        ...

    def count_tokens(self, texts: list[str]) -> list[int]:
        """Token count of each text with the encoder's own tokenizer (special tokens included)."""
        ...


class BGEEncoder:
    """BAAI/bge-base-en-v1.5 at a pinned revision. Batches are fixed-size and ordered.

    ``max_tokens`` is the model's sequence limit: longer inputs are cut by the tokenizer."""

    def __init__(
        self,
        model: str,
        revision: str,
        *,
        device: str = "cpu",
        batch_size: int = 64,
        normalize: bool = True,
        max_tokens: int = 512,
    ) -> None:
        module: Any = importlib.import_module("sentence_transformers")
        self._model = module.SentenceTransformer(model, revision=revision, device=device)
        self._model.max_seq_length = max_tokens
        self.model_id = model
        self.revision = revision
        self.batch_size = batch_size
        self.normalize = normalize
        self.max_tokens = max_tokens
        getter = (
            getattr(self._model, "get_embedding_dimension", None)
            or self._model.get_sentence_embedding_dimension
        )
        self.dimension = int(getter())

    def encode(self, texts: list[str]) -> np.ndarray:
        if not texts:
            return np.zeros((0, self.dimension), dtype=np.float32)
        vectors = self._model.encode(
            texts,
            batch_size=self.batch_size,
            normalize_embeddings=self.normalize,
            convert_to_numpy=True,
            show_progress_bar=False,
        )
        return np.asarray(vectors, dtype=np.float32)

    def count_tokens(self, texts: list[str]) -> list[int]:
        if not texts:
            return []
        encoded = self._model.tokenizer(
            list(texts), add_special_tokens=True, truncation=False, verbose=False
        )
        return [len(ids) for ids in encoded["input_ids"]]


class CachedEncoder:
    """Wrap an encoder and memoize vectors and token counts by exact text."""

    def __init__(self, inner: Encoder) -> None:
        self.inner = inner
        self.model_id = inner.model_id
        self.revision = inner.revision
        self.dimension = inner.dimension
        self._cache: dict[str, np.ndarray] = {}
        self._tokens: dict[str, int] = {}

    def encode(self, texts: list[str]) -> np.ndarray:
        missing = sorted({t for t in texts if t not in self._cache})
        if missing:
            vectors = self.inner.encode(missing)
            for text, vector in zip(missing, vectors, strict=True):
                self._cache[text] = vector
        if not texts:
            return np.zeros((0, self.dimension), dtype=np.float32)
        return np.stack([self._cache[t] for t in texts]).astype(np.float32)

    def count_tokens(self, texts: list[str]) -> list[int]:
        missing = sorted({t for t in texts if t not in self._tokens})
        if missing:
            for text, count in zip(missing, self.inner.count_tokens(missing), strict=True):
                self._tokens[text] = count
        return [self._tokens[t] for t in texts]


def load_encoder(
    model: str,
    revision: str,
    *,
    device: str,
    batch_size: int,
    normalize: bool,
    max_tokens: int = 512,
) -> CachedEncoder:
    return CachedEncoder(
        BGEEncoder(
            model,
            revision,
            device=device,
            batch_size=batch_size,
            normalize=normalize,
            max_tokens=max_tokens,
        )
    )
