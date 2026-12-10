"""K3: NER per chunk with the LLM, exact offsets, regex mention recall.

Ported from TuanHV ``extraction/mention_recall.py`` (adjacent capitalized words, dates, years)
and the validation idea of ``_validated_stage1_mentions`` (code computes offsets from the
model's occurrence number; invalid items are rejected one by one).
"""

from __future__ import annotations

import json
import re
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass, field
from typing import Any

from scigraph import ids
from scigraph.llm.ollama_client import RETRY_SUFFIX, LLMResult, OllamaClient
from scigraph.llm.prompts import Prompt, render_user
from scigraph.models import Chunk, ErrorRecord, Mention, Sentence, Source
from scigraph.text.normalize import FULL_DATE_PATTERNS, YEAR_PATTERN, is_value_surface

STAGE = "k3_ner"
# K3.2 step 3: pronouns are never mentions (Qwen replaces them at K4).
PRONOUNS = frozenset(
    {
        "he",
        "she",
        "it",
        "they",
        "his",
        "her",
        "hers",
        "its",
        "their",
        "theirs",
        "him",
        "them",
        "himself",
        "herself",
        "itself",
        "themselves",
    }
)
GENERIC_DETERMINERS = frozenset({"the", "a", "an"})
# Capitalized words that do not start a name when they open a sentence (recall only).
FUNCTION_WORDS = frozenset(
    {
        "a",
        "an",
        "the",
        "in",
        "on",
        "at",
        "of",
        "for",
        "to",
        "from",
        "by",
        "with",
        "and",
        "but",
        "or",
        "as",
        "after",
        "before",
        "during",
        "since",
        "until",
        "when",
        "while",
        "although",
        "though",
        "however",
        "following",
        "between",
        "under",
        "over",
        "into",
        "upon",
        "he",
        "she",
        "it",
        "they",
        "his",
        "her",
        "its",
        "their",
        "this",
        "that",
        "these",
        "those",
        "there",
        "here",
        "we",
        "i",
        "you",
        "our",
        "my",
        "also",
        "then",
        "both",
        "many",
        "some",
        "several",
        "each",
        "every",
        "no",
        "not",
        "if",
        "according",
    }
)
_WORD = re.compile(r"[^\W\d_][\w'’\-]*")


@dataclass
class Candidate:
    start: int  # chunk-local
    end: int
    surface: str
    origin: str  # "llm" | "recall"
    seq: int


@dataclass
class NERResult:
    mentions: list[Mention]
    errors: list[ErrorRecord] = field(default_factory=list)
    logs: list[dict[str, Any]] = field(default_factory=list)


def validate_ner_payload(value: Any) -> dict[str, Any]:
    if not isinstance(value, dict) or not isinstance(value.get("mentions"), list):
        raise ValueError('expected an object with a "mentions" list')
    if not all(isinstance(item, dict) for item in value["mentions"]):
        raise ValueError("every mention must be an object")
    return value


def locate_occurrence(text: str, surface: str, occurrence: int) -> tuple[int, int, bool] | None:
    """Return (start, end, used_fallback) of the occurrence-th whole-word match."""
    pattern = re.compile(r"(?<!\w)" + re.escape(surface) + r"(?!\w)")
    matches = list(pattern.finditer(text))
    if 1 <= occurrence <= len(matches):
        match = matches[occurrence - 1]
        return match.start(), match.end(), False
    if len(matches) == 1:
        return matches[0].start(), matches[0].end(), True
    return None


def is_pronoun_or_generic(surface: str) -> bool:
    if surface.lower() in PRONOUNS:
        return True
    words = surface.split()
    return (
        len(words) >= 2 and words[0].lower() in GENERIC_DETERMINERS and not words[1][:1].isupper()
    )


def _overlaps(start: int, end: int, spans: list[tuple[int, int]]) -> bool:
    return any(start < b and a < end for a, b in spans)


def recall_candidates(
    text: str, occupied: list[tuple[int, int]], sentence_starts: set[int], seq_start: int
) -> list[Candidate]:
    """K3.2 step 4: full dates, years, multi-word capitalized names not covered yet."""
    spans = list(occupied)
    found: list[Candidate] = []
    seq = seq_start

    def add(start: int, end: int) -> None:
        nonlocal seq
        if start >= end or _overlaps(start, end, spans):
            return
        found.append(Candidate(start, end, text[start:end], "recall", seq))
        spans.append((start, end))
        seq += 1

    date_spans: list[tuple[int, int]] = []
    for pattern in FULL_DATE_PATTERNS:
        for match in pattern.finditer(text):
            date_spans.append(match.span())
    for start, end in sorted(date_spans):
        add(start, end)
    for match in YEAR_PATTERN.finditer(text):
        if not _overlaps(match.start(), match.end(), date_spans):
            add(match.start(), match.end())
    words = list(_WORD.finditer(text))
    index = 0
    while index < len(words):
        if not words[index].group(0)[0].isupper():
            index += 1
            continue
        last = index
        while (
            last + 1 < len(words)
            and text[words[last].end() : words[last + 1].start()] == " "
            and words[last + 1].group(0)[0].isupper()
        ):
            last += 1
        first = index
        if words[first].start() in sentence_starts:
            while first <= last and words[first].group(0).lower() in FUNCTION_WORDS:
                first += 1
        if last - first >= 1:
            add(words[first].start(), words[last].end())
        index = last + 1
    return found


def resolve_overlaps(candidates: list[Candidate]) -> tuple[list[Candidate], list[Candidate]]:
    """K3.2 step 5: longer wins, then origin llm, then smaller start."""
    ranked = sorted(
        candidates,
        key=lambda c: (-(c.end - c.start), 0 if c.origin == "llm" else 1, c.start, c.seq),
    )
    kept: list[Candidate] = []
    dropped: list[Candidate] = []
    for candidate in ranked:
        if _overlaps(candidate.start, candidate.end, [(k.start, k.end) for k in kept]):
            dropped.append(candidate)
        else:
            kept.append(candidate)
    return sorted(kept, key=lambda c: (c.start, c.end)), dropped


def process_chunk_output(
    source: Source,
    chunk: Chunk,
    items: list[dict[str, Any]],
    sentence_starts: set[int],
) -> tuple[list[Candidate], list[ErrorRecord]]:
    errors: list[ErrorRecord] = []

    def error(code: str, message: str, level: str = "error") -> None:
        errors.append(
            ErrorRecord(
                stage=STAGE,
                code=code,
                level=level,
                message=message,
                source_id=source.source_id,
                chunk_id=chunk.chunk_id,
            )
        )

    llm: list[Candidate] = []
    for seq, item in enumerate(items):
        surface = item.get("surface_form")
        occurrence = item.get("occurrence", 1)
        if isinstance(occurrence, str) and occurrence.strip().isdigit():
            occurrence = int(occurrence)
        if not isinstance(surface, str) or not surface.strip() or not isinstance(occurrence, int):
            error("INVALID_MENTION_ITEM", f"item {seq} rejected: {item!r}"[:300])
            continue
        surface = surface.strip()
        located = locate_occurrence(chunk.text, surface, occurrence)
        if located is None:
            error("MENTION_NOT_FOUND", f"{surface!r} occurrence {occurrence} not in chunk")
            continue
        start, end, fallback = located
        if fallback:
            error(
                "OCCURRENCE_FALLBACK",
                f"{surface!r} occurrence {occurrence} -> only match",
                level="warning",
            )
        if is_pronoun_or_generic(surface):
            error("PRONOUN_OR_GENERIC", f"{surface!r} rejected")
            continue
        llm.append(Candidate(start, end, surface, "llm", seq))
    recalled = recall_candidates(
        chunk.text, [(c.start, c.end) for c in llm], sentence_starts, seq_start=len(items)
    )
    kept, dropped = resolve_overlaps(llm + recalled)
    for candidate in dropped:
        error(
            "OVERLAPPING_MENTION", f"{candidate.surface!r} overlaps a kept mention", level="warning"
        )
    return kept, errors


def render_ner_prompt(prompt: Prompt, chunk: Chunk) -> str:
    return render_user(prompt.user_template, chunk_text=chunk.text)


def run_ner(
    sources: list[Source],
    chunks: list[Chunk],
    sentences: list[Sentence],
    client: OllamaClient,
    prompt: Prompt,
    *,
    concurrency: int,
) -> NERResult:
    source_by_id = {s.source_id: s for s in sources}
    ordered = sorted(chunks, key=lambda c: (c.source_id, c.start, c.end, c.chunk_id))

    def call(chunk: Chunk) -> LLMResult:
        return client.call_json(
            stage=STAGE,
            chunk_id=chunk.chunk_id,
            prompt_version=prompt.version,
            system=prompt.system,
            user=render_ner_prompt(prompt, chunk),
            validate=validate_ner_payload,
        )

    with ThreadPoolExecutor(max_workers=concurrency) as pool:
        results = list(pool.map(call, ordered))

    starts_by_source: dict[str, list[int]] = {}
    for sentence in sentences:
        starts_by_source.setdefault(sentence.source_id, []).append(sentence.start)
    registry: dict[str, dict[str, Any]] = {}
    errors: list[ErrorRecord] = []
    logs: list[dict[str, Any]] = []
    for chunk, result in zip(ordered, results, strict=True):
        source = source_by_id[chunk.source_id]
        logs.extend(result.logs)
        if not result.ok or result.parsed is None:
            # Spec 5.3: a chunk whose LLM call failed has no mentions at all (no recall either).
            errors.append(
                ErrorRecord(
                    stage=STAGE,
                    code=result.error_code or "LLM_ERROR",
                    message=(result.error_message or "")[:300],
                    source_id=source.source_id,
                    chunk_id=chunk.chunk_id,
                )
            )
            continue
        items: list[dict[str, Any]] = result.parsed["mentions"]
        local_starts = {
            s - chunk.start
            for s in starts_by_source.get(source.source_id, [])
            if chunk.start <= s < chunk.end
        }
        kept, chunk_errors = process_chunk_output(source, chunk, items, local_starts)
        errors.extend(chunk_errors)
        for candidate in kept:
            start, end = chunk.start + candidate.start, chunk.start + candidate.end
            mid = ids.mention_id(source.source_id, start, end, candidate.surface)
            existing = registry.get(mid)
            if existing is not None:
                if chunk.chunk_id not in existing["chunk_ids"]:
                    existing["chunk_ids"].append(chunk.chunk_id)
                continue
            registry[mid] = {
                "mention_id": mid,
                "source_id": source.source_id,
                "chunk_ids": [chunk.chunk_id],
                "start": start,
                "end": end,
                "surface_form": candidate.surface,
                "is_value": is_value_surface(candidate.surface),
                "origin": candidate.origin,
            }
    mentions = sorted(
        (Mention(**value) for value in registry.values()),
        key=lambda m: (m.source_id, m.start, m.end, m.mention_id),
    )
    return NERResult(mentions, errors, logs)


@dataclass(frozen=True)
class CachedName:
    """A K3 name of a second prompt read from the LLM cache (K5.4c); never a Mention record."""

    chunk_id: str
    start: int  # source offsets
    end: int
    surface: str
    is_value: bool


def cached_ner_names(
    sources: list[Source],
    chunks: list[Chunk],
    sentences: list[Sentence],
    client: OllamaClient,
    prompt: Prompt,
) -> tuple[dict[str, list[CachedName]], list[str]]:
    """K5.4c input (M29d, docs/DECISIONS.md D-M29d-1): the K3 output of ``prompt`` for every chunk,
    taken from the LLM cache only. Keys are tried in the order ``call_json`` uses (first call,
    then the retry with ``RETRY_SUFFIX``); the first cached answer that passes the K3 schema is
    processed as K3 does (located occurrences, regex recall, overlap rule). No request is ever
    sent. Returns the names by chunk_id and the chunk_ids without a usable cached answer."""
    source_by_id = {s.source_id: s for s in sources}
    starts_by_source: dict[str, list[int]] = {}
    for sentence in sentences:
        starts_by_source.setdefault(sentence.source_id, []).append(sentence.start)
    names: dict[str, list[CachedName]] = {}
    missing: list[str] = []
    for chunk in sorted(chunks, key=lambda c: (c.source_id, c.start, c.end, c.chunk_id)):
        user = render_ner_prompt(prompt, chunk)
        parsed = None
        for text in (user, user + "\n\n" + RETRY_SUFFIX):
            response = client._read_cache(client.cache_key(prompt.version, prompt.system, text))
            if response is None:
                continue
            try:
                parsed = validate_ner_payload(json.loads(response["content"]))
                break
            except (json.JSONDecodeError, ValueError, TypeError, KeyError):
                continue
        if parsed is None:
            missing.append(chunk.chunk_id)
            continue
        local_starts = {
            s - chunk.start
            for s in starts_by_source.get(chunk.source_id, [])
            if chunk.start <= s < chunk.end
        }
        source = source_by_id[chunk.source_id]
        kept, _ = process_chunk_output(source, chunk, parsed["mentions"], local_starts)
        names[chunk.chunk_id] = [
            CachedName(
                chunk.chunk_id,
                chunk.start + c.start,
                chunk.start + c.end,
                c.surface,
                is_value_surface(c.surface),
            )
            for c in kept
        ]
    return names, missing
