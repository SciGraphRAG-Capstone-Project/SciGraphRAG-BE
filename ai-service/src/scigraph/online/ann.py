"""Q5: question vector (Q5.0) and Triple ANN per sub-step search text (spec 04 Q5). No LLM call;
creates no path.

Q5.0 embeds the original question once per question, with the query instruction, before Q6 and
only when Q3-Q4 gave no failure code; Q6.7 and Q7.1 (ChunkSim) use it. It never searches chunks or
picks seeds. sg_triple calls ``ann_for`` for the root step already in Q4 (spec 04b): same cache, no
extra embed.
"""

from __future__ import annotations

import hashlib
import re
import time
from typing import Any

import numpy as np

from scigraph.online.config import OnlineConfig
from scigraph.online.kg_memory import KGMemory
from scigraph.online.models import Step


def vector_hash(q: Any) -> str:
    data = q.tobytes() if isinstance(q, np.ndarray) else str(q).encode("utf-8")
    return hashlib.sha256(data).hexdigest()[:16]


def search_text(kg: KGMemory, step: Step, bindings: dict[str, str]) -> str:
    """Q5.1: bound variables of the path become entity names (``?x1``, never ``?x10``). Also the
    "Missing step" line of a partial path (spec 06b 3.4)."""
    text = step.semantic_search_text
    for var, entity in bindings.items():
        name = kg.entity[entity].canonical_name
        text = re.sub(re.escape(var) + r"(?![a-z0-9_])", lambda _m, n=name: n, text)
    return text


class TripleANN:
    """``ann_for`` caches by text within one question; call ``reset`` between questions."""

    def __init__(self, config: OnlineConfig, kg: KGMemory, vectors: Any, encoder: Any) -> None:
        self.config = config
        self.kg = kg
        self.vectors = vectors
        self.encoder = encoder
        self.cache: dict[str, tuple[Any, dict[str, int], list[tuple[str, float]]]] = {}
        self.trace: list[dict[str, Any]] = []
        self._traced: set[tuple[str | None, str]] = set()
        self._dropped: dict[str, int] = {}
        self.seconds = 0.0  # time spent embedding and searching (Q5 cost)
        self.q_question: Any = None

    def reset(self) -> None:
        self.seconds = 0.0
        self.q_question = None
        self.cache.clear()
        self.trace = []
        self._traced = set()
        self._dropped = {}

    def question_vector(self, question: str) -> Any:
        """Q5.0: the original question, embedded once per question with the query instruction."""
        if self.q_question is None:
            started = time.perf_counter()
            instruction = self.config.embedding.query_instruction
            self.q_question = self.encoder.encode(question, instruction=instruction)
            self.seconds += time.perf_counter() - started
        return self.q_question

    def trace_dict(self) -> dict[str, Any]:
        """Trace ``ann`` (Q5.4): the question vector hash and one row per step and text."""
        q = self.q_question
        return {
            "q_question_sha256": vector_hash(q) if q is not None else None,
            "searches": list(self.trace),
        }

    def search_text(self, step: Step, bindings: dict[str, str]) -> str:
        return search_text(self.kg, step, bindings)

    def ann_for(self, text: str, step_id: str | None = None):
        if text not in self.cache:
            started = time.perf_counter()
            q = self.encoder.encode(text, instruction=self.config.embedding.query_instruction)
            top_k = self.config.ann.top_k
            raw = self.vectors.ann("triple_context", q, top_k * self.config.ann.overfetch)
            kept = [(c, float(s)) for c, s in raw if c in self.kg.claim]
            hits = kept[:top_k]
            rank = {c: i + 1 for i, (c, _) in enumerate(hits)}
            self.cache[text] = (q, rank, hits)
            self._dropped[text] = len(raw) - len(kept)
            self.seconds += time.perf_counter() - started
        key = (step_id, text)
        if key not in self._traced:
            self._traced.add(key)
            q, _, hits = self.cache[text]
            self.trace.append(
                {
                    "step_id": step_id,
                    "text": text,
                    "q_sha256": vector_hash(q),
                    "hits": [[c, round(s, 6)] for c, s in hits],
                    "dropped_not_in_kg": self._dropped[text],
                }
            )
        return self.cache[text]
