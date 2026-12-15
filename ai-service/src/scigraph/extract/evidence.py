"""K4.5: evidence sentences computed from mention positions (never from the LLM quote).

An endpoint "replaced" by Qwen (``subject_pronoun`` / ``object_pronoun`` not null) has no position
of its own: the pronoun has no offset and the mention it points to may sit in another sentence or
before the chunk. So the evidence comes from the other endpoint, or from the sentences that hold
the subject pronoun when both endpoints were replaced.
"""

from __future__ import annotations

import re
from dataclasses import dataclass

from scigraph import ids
from scigraph.models import Evidence, Sentence, Source

# K4.4 codes, in check order, and their pronoun_summary keys (K8.1).
PRONOUN_REJECTIONS = {
    "CANDIDATE_WITHOUT_PRONOUN": "rejected_candidate_without_pronoun",
    "PRONOUN_NOT_IN_TEXT": "rejected_not_in_text",
    "PRONOUN_TO_VALUE": "rejected_to_value",
    "PRONOUN_NUMBER_MISMATCH": "rejected_number_mismatch",
    "NO_GROUNDABLE_ENDPOINT": "rejected_no_groundable_endpoint",
}


class EvidenceError(Exception):
    def __init__(self, code: str, message: str) -> None:
        super().__init__(message)
        self.code = code


@dataclass(frozen=True)
class Endpoint:
    """A relation endpoint: the K3 mention it maps to and the pronoun Qwen replaced, if any."""

    mention_id: str
    start: int
    end: int
    pronoun: str | None = None

    @property
    def replaced(self) -> bool:
        return self.pronoun is not None


def word_pattern(phrase: str) -> re.Pattern[str]:
    """``(?<!\\w)phrase(?!\\w)``, case-insensitive (K4.4 PRONOUN_NOT_IN_TEXT, K4.5)."""
    return re.compile(r"(?<!\w)" + re.escape(phrase) + r"(?!\w)", re.IGNORECASE)


def sentences_at(endpoint: Endpoint, sentences: list[Sentence]) -> list[Sentence]:
    """S(m): sentences (of the chunk) that contain (overlap) the mention span."""
    return [s for s in sentences if s.start < endpoint.end and endpoint.start < s.end]


def sentences_with(phrase: str, sentences: list[Sentence], source: Source) -> list[Sentence]:
    pattern = word_pattern(phrase)
    return [s for s in sentences if pattern.search(source.text[s.start : s.end])]


def evidence_sentences(
    source: Source, chunk_sentences: list[Sentence], subject: Endpoint, obj: Endpoint
) -> list[Sentence]:
    """The K4.5 rule; ``chunk_sentences`` are the sentences of the relation's chunk, in order."""
    if subject.replaced and obj.replaced:
        selected = sentences_with(subject.pronoun or "", chunk_sentences, source)
        if not selected:
            raise EvidenceError(
                "NO_GROUNDABLE_ENDPOINT",
                f"both endpoints replaced and no sentence holds {subject.pronoun!r}",
            )
    else:
        grounded = [e for e in (subject, obj) if not e.replaced]
        selected = []
        for endpoint in grounded:
            found = sentences_at(endpoint, chunk_sentences)
            if not found:
                raise EvidenceError(
                    "EVIDENCE_OUTSIDE_CHUNK",
                    f"{endpoint.mention_id} is in no sentence of the chunk",
                )
            selected += found
    first = min(s.index for s in selected)
    last = max(s.index for s in selected)
    return [s for s in chunk_sentences if first <= s.index <= last]


def compute_evidence(
    source: Source, chunk_sentences: list[Sentence], subject: Endpoint, obj: Endpoint
) -> Evidence:
    span = evidence_sentences(source, chunk_sentences, subject, obj)
    start, end = span[0].start, span[-1].end
    text = source.text[start:end]
    return Evidence(
        evidence_id=ids.evidence_id(source.source_id, start, end, text),
        source_id=source.source_id,
        start=start,
        end=end,
        text=text,
        text_sha256=ids.sha256_text(text),
        sentence_ids=[s.sentence_id for s in span],
    )
