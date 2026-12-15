"""K4: OpenIE over K3 mentions, with Qwen resolving pronouns in the same call (spec K4.1-K4.5).

One LLM call per chunk that has K3 mentions. Endpoints are local ids: ``m1, m2, ...`` (mentions of
the chunk) or ``a1, a2, ...`` (earlier names of the same page, before the chunk). When the TEXT uses
a pronoun or a pointing phrase, Qwen uses the id of the name it points to and copies the pronoun
into ``subject_pronoun`` / ``object_pronoun``; the code checks that answer (K4.4).
"""

from __future__ import annotations

import json
from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass, field
from typing import Any

from scigraph import ids
from scigraph.extract.evidence import (
    Endpoint,
    EvidenceError,
    compute_evidence,
    word_pattern,
)
from scigraph.llm.ollama_client import LLMResult, OllamaClient
from scigraph.llm.prompts import Prompt, render_user
from scigraph.models import (
    Chunk,
    ErrorRecord,
    Evidence,
    Mention,
    RawRelation,
    Sentence,
    Source,
)
from scigraph.text.normalize import collapse_spaces, name_key

STAGE = "k4_openie"
# K4.4 PRONOUN_NUMBER_MISMATCH: singular pronouns that cannot point to "A and B" / "A & B".
SINGULAR_PRONOUNS = frozenset(
    {"he", "him", "his", "himself", "she", "her", "hers", "herself", "it", "its", "itself"}
)


@dataclass
class OpenIEResult:
    raw_relations: list[RawRelation]
    evidence: list[Evidence]
    errors: list[ErrorRecord] = field(default_factory=list)
    logs: list[dict[str, Any]] = field(default_factory=list)


@dataclass(frozen=True)
class ChunkInput:
    """K4.1: local ids (m1.., a1..) -> mentions, and the two JSON lists sent to Qwen.

    ``first_local`` is the local id of the first name of the page (a1) when it is a candidate."""

    local: dict[str, Mention]
    mentions_json: str
    candidates_json: str
    first_local: str | None = None

    def is_candidate(self, local_id: str) -> bool:
        return local_id.startswith("a")

    def is_first_name(self, local_id: str) -> bool:
        return local_id == self.first_local


def validate_openie_payload(value: Any) -> dict[str, Any]:
    if not isinstance(value, dict) or not isinstance(value.get("relations"), list):
        raise ValueError('expected an object with a "relations" list')
    if not all(isinstance(item, dict) for item in value["relations"]):
        raise ValueError("every relation must be an object")
    return value


def ordinal(n: int) -> str:
    suffixes = {1: "st", 2: "nd", 3: "rd"}
    suffix = "th" if 10 <= n % 100 <= 20 else suffixes.get(n % 10, "th")
    return f"{n}{suffix}"


FIRST_NAME_LABEL = " (first name on this page, usually the page subject)"


def first_name(source_mentions: list[Mention]) -> Mention | None:
    """The name mention (not a value) with the smallest start in the source (K4.1 step a)."""
    names = [m for m in source_mentions if not m.is_value]
    return min(names, key=lambda m: (m.start, m.end, m.mention_id)) if names else None


@dataclass(frozen=True)
class Candidates:
    first: Mention | None  # the first name of the page, shown as a1 with its label
    nearest: list[Mention]  # ascending start


def antecedent_candidates(
    chunk: Chunk,
    chunk_mentions: list[Mention],
    source_mentions: list[Mention],
    limit: int,
    *,
    include_first_name: bool = True,
) -> Candidates:
    """K4.1 (amended 25/11, E8): the first name of the page, if it ends before the chunk and no
    chunk mention has its name_key, plus up to ``limit`` names of the same source that end before
    the chunk, nearest first, one per name_key (none equal to the first name or to a chunk
    mention). A first chunk has no candidates: nothing ends before it."""
    taken = {name_key(m.surface_form) for m in chunk_mentions}
    first = first_name(source_mentions) if include_first_name else None
    if first is not None and (first.end > chunk.start or name_key(first.surface_form) in taken):
        first = None
    if first is not None:
        taken.add(name_key(first.surface_form))
    before = [m for m in source_mentions if not m.is_value and m.end <= chunk.start]
    picked: list[Mention] = []
    for mention in sorted(before, key=lambda m: (-m.start, -m.end, m.mention_id)):
        if len(picked) >= limit:
            break
        key = name_key(mention.surface_form)
        if key in taken:
            continue
        taken.add(key)
        picked.append(mention)
    return Candidates(first, sorted(picked, key=lambda m: (m.start, m.end, m.mention_id)))


def chunk_input(
    chunk: Chunk,
    mentions: list[Mention],
    source_mentions: list[Mention],
    max_candidates: int,
    *,
    include_first_name: bool = True,
) -> ChunkInput:
    ordered = sorted(mentions, key=lambda m: (m.start, m.end, m.mention_id))
    local: dict[str, Mention] = {}
    shown: dict[str, str] = {}
    seen: dict[str, int] = {}
    for number, m in enumerate(ordered, start=1):
        local[f"m{number}"] = m
        seen[m.surface_form] = seen.get(m.surface_form, 0) + 1
        count = seen[m.surface_form]
        label = m.surface_form if count == 1 else f"{m.surface_form} ({ordinal(count)} occurrence)"
        shown[f"m{number}"] = label
    found = antecedent_candidates(
        chunk, ordered, source_mentions, max_candidates, include_first_name=include_first_name
    )
    candidates: dict[str, str] = {}
    first_local = None
    if found.first is not None:
        first_local = "a1"
        local[first_local] = found.first
        candidates[first_local] = found.first.surface_form + FIRST_NAME_LABEL  # prompt only
    for m in found.nearest:
        number = f"a{len(candidates) + 1}"
        local[number] = m
        candidates[number] = m.surface_form
    return ChunkInput(
        local,
        json.dumps(shown, ensure_ascii=False),
        json.dumps(candidates, ensure_ascii=False),
        first_local,
    )


def _as_str(value: Any) -> str | None:
    if isinstance(value, str):
        return value
    if isinstance(value, int) and not isinstance(value, bool):
        return str(value)
    return None


def _pronoun(value: Any) -> tuple[bool, str | None]:
    """K4.3 step 2: (valid, pronoun) with blanks stripped and "" read as null."""
    if value is None:
        return True, None
    if not isinstance(value, str):
        return False, None
    return True, value.strip() or None


def pronoun_check(
    chunk: Chunk, mention: Mention, pronoun: str | None, candidate: bool
) -> str | None:
    """K4.4 for one endpoint: the first failing code, or None."""
    if candidate and pronoun is None:
        return "CANDIDATE_WITHOUT_PRONOUN"
    if pronoun is None:
        return None
    if not word_pattern(pronoun).search(chunk.text):
        return "PRONOUN_NOT_IN_TEXT"
    if mention.is_value:
        return "PRONOUN_TO_VALUE"
    if pronoun.lower() in SINGULAR_PRONOUNS and (
        " and " in mention.surface_form or " & " in mention.surface_form
    ):
        return "PRONOUN_NUMBER_MISMATCH"
    return None


@dataclass
class _Draft:
    relation_id: str
    subject: Mention
    obj: Mention
    subject_pronoun: str | None
    object_pronoun: str | None
    subject_from_candidate: bool
    object_from_candidate: bool
    subject_is_first_name: bool
    object_is_first_name: bool
    relation_text: str
    llm_quote: str


def process_relations(
    source: Source,
    chunk: Chunk,
    items: list[dict[str, Any]],
    given: ChunkInput,
    chunk_sentences: list[Sentence],
) -> tuple[list[RawRelation], list[Evidence], list[ErrorRecord]]:
    """K4.3: map local ids, reject bad items, check pronouns, deduplicate, compute evidence."""
    errors: list[ErrorRecord] = []

    def error(code: str, message: str, level: str = "error") -> None:
        errors.append(
            ErrorRecord(
                stage=STAGE,
                code=code,
                level=level,
                message=message[:300],
                source_id=source.source_id,
                chunk_id=chunk.chunk_id,
            )
        )

    drafts: dict[tuple[str, str, str], _Draft] = {}
    seen_ids: set[str] = set()
    for index, item in enumerate(items):
        relation_id = _as_str(item.get("relation_id"))
        subject_local = _as_str(item.get("subject"))
        object_local = _as_str(item.get("object"))
        relation_text = item.get("relation_text")
        quote = item.get("evidence_quote", "")
        subject_ok, subject_pronoun = _pronoun(item.get("subject_pronoun"))
        object_ok, object_pronoun = _pronoun(item.get("object_pronoun"))
        if (
            relation_id is None
            or subject_local is None
            or object_local is None
            or not isinstance(relation_text, str)
            or not isinstance(quote, (str, type(None)))
            or not subject_ok
            or not object_ok
        ):
            error("INVALID_RELATION_ITEM", f"item {index} rejected: {item!r}")
            continue
        if relation_id in seen_ids:
            error("DUPLICATE_RELATION_ID", f"relation_id {relation_id!r} repeated")
            continue
        seen_ids.add(relation_id)
        subject_local, object_local = subject_local.strip(), object_local.strip()
        subject, obj = given.local.get(subject_local), given.local.get(object_local)
        if subject is None or obj is None:
            error("UNKNOWN_MENTION_ID", f"{relation_id}: {subject_local!r} / {object_local!r}")
            continue
        if subject.mention_id == obj.mention_id:
            error("SELF_RELATION", f"{relation_id}: subject equals object")
            continue
        text = collapse_spaces(relation_text.lower())
        if not text:
            error("EMPTY_RELATION", f"{relation_id}: empty relation_text")
            continue
        draft = _Draft(
            relation_id=relation_id,
            subject=subject,
            obj=obj,
            subject_pronoun=subject_pronoun,
            object_pronoun=object_pronoun,
            subject_from_candidate=given.is_candidate(subject_local),
            object_from_candidate=given.is_candidate(object_local),
            subject_is_first_name=given.is_first_name(subject_local),
            object_is_first_name=given.is_first_name(object_local),
            relation_text=text,
            llm_quote=quote or "",
        )
        failed = pronoun_check(
            chunk, subject, subject_pronoun, draft.subject_from_candidate
        ) or pronoun_check(chunk, obj, object_pronoun, draft.object_from_candidate)
        if failed is not None:
            error(failed, f"{relation_id}: {item!r}")
            continue
        key = (subject.mention_id, text, obj.mention_id)
        kept = drafts.get(key)
        if kept is not None:
            error(
                "DUPLICATE_RELATION", f"{relation_id}: duplicate of {kept.relation_id}", "warning"
            )
            kept.subject_pronoun = kept.subject_pronoun or subject_pronoun
            kept.object_pronoun = kept.object_pronoun or object_pronoun
            continue
        drafts[key] = draft

    relations: list[RawRelation] = []
    evidence: dict[str, Evidence] = {}
    for draft in drafts.values():
        subject = Endpoint(
            draft.subject.mention_id, draft.subject.start, draft.subject.end, draft.subject_pronoun
        )
        obj = Endpoint(draft.obj.mention_id, draft.obj.start, draft.obj.end, draft.object_pronoun)
        try:
            evd = compute_evidence(source, chunk_sentences, subject, obj)
        except EvidenceError as exc:
            error(exc.code, f"{draft.relation_id}: {exc}")
            continue
        evidence.setdefault(evd.evidence_id, evd)
        relations.append(
            RawRelation(
                raw_relation_key=ids.raw_relation_key(chunk.chunk_id, draft.relation_id),
                chunk_id=chunk.chunk_id,
                local_relation_id=draft.relation_id,
                subject_mention_id=draft.subject.mention_id,
                object_mention_id=draft.obj.mention_id,
                subject_pronoun=draft.subject_pronoun,
                object_pronoun=draft.object_pronoun,
                subject_from_candidate=draft.subject_from_candidate,
                object_from_candidate=draft.object_from_candidate,
                subject_is_first_name=draft.subject_is_first_name,
                object_is_first_name=draft.object_is_first_name,
                relation_text=draft.relation_text,
                llm_quote=draft.llm_quote,
                evidence_id=evd.evidence_id,
            )
        )
    return relations, list(evidence.values()), errors


def render_openie_prompt(prompt: Prompt, chunk: Chunk, given: ChunkInput) -> str:
    return render_user(
        prompt.user_template,
        chunk_text=chunk.text,
        mentions_json=given.mentions_json,
        candidates_json=given.candidates_json,
    )


def chunk_sentences_of(chunk: Chunk, sentences: dict[str, Sentence]) -> list[Sentence]:
    return sorted((sentences[sid] for sid in chunk.sentence_ids), key=lambda s: s.index)


def run_openie(
    sources: list[Source],
    chunks: list[Chunk],
    sentences: list[Sentence],
    mentions: list[Mention],
    client: OllamaClient,
    prompt: Prompt,
    *,
    max_candidates: int,
    include_first_name: bool,
    concurrency: int,
) -> OpenIEResult:
    source_by_id = {s.source_id: s for s in sources}
    sentence_by_id = {s.sentence_id: s for s in sentences}
    mentions_in: dict[str, list[Mention]] = {}
    mentions_of_source: dict[str, list[Mention]] = {}
    for mention in mentions:
        mentions_of_source.setdefault(mention.source_id, []).append(mention)
        for cid in mention.chunk_ids:
            mentions_in.setdefault(cid, []).append(mention)
    ordered = [
        c
        for c in sorted(chunks, key=lambda c: (c.source_id, c.start, c.end, c.chunk_id))
        if mentions_in.get(c.chunk_id)  # a chunk without K3 mentions is not sent
    ]
    inputs = {
        c.chunk_id: chunk_input(
            c,
            mentions_in[c.chunk_id],
            mentions_of_source[c.source_id],
            max_candidates,
            include_first_name=include_first_name,
        )
        for c in ordered
    }

    def call(chunk: Chunk) -> LLMResult:
        return client.call_json(
            stage=STAGE,
            chunk_id=chunk.chunk_id,
            prompt_version=prompt.version,
            system=prompt.system,
            user=render_openie_prompt(prompt, chunk, inputs[chunk.chunk_id]),
            validate=validate_openie_payload,
        )

    with ThreadPoolExecutor(max_workers=concurrency) as pool:
        results = list(pool.map(call, ordered))

    relations: list[RawRelation] = []
    evidence: dict[str, Evidence] = {}
    errors: list[ErrorRecord] = []
    logs: list[dict[str, Any]] = []
    for chunk, result in zip(ordered, results, strict=True):
        source = source_by_id[chunk.source_id]
        logs.extend(result.logs)
        if not result.ok or result.parsed is None:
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
        chunk_relations, chunk_evidence, chunk_errors = process_relations(
            source,
            chunk,
            result.parsed["relations"],
            inputs[chunk.chunk_id],
            chunk_sentences_of(chunk, sentence_by_id),
        )
        relations.extend(chunk_relations)
        for item in chunk_evidence:
            evidence.setdefault(item.evidence_id, item)
        errors.extend(chunk_errors)
    return OpenIEResult(
        raw_relations=relations,
        evidence=sorted(evidence.values(), key=lambda e: (e.source_id, e.start, e.end)),
        errors=errors,
        logs=logs,
    )
