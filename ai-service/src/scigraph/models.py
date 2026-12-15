"""Record schemas (spec section 4.2). Every record is frozen and rejects unknown fields."""

from __future__ import annotations

from typing import Literal

from pydantic import BaseModel, ConfigDict

ResolutionRule = Literal[
    "VALUE", "SHORT_NAME", "EXACT_NAME", "NEW", "TITLE_ALIAS", "TITLE_NAME_ALIAS"
]
RESOLUTION_RULES: tuple[str, ...] = (
    "VALUE",
    "SHORT_NAME",
    "EXACT_NAME",
    "NEW",
    "TITLE_ALIAS",
    "TITLE_NAME_ALIAS",
)
SynonymFilterReason = Literal["value_mismatch", "value_like", "number_mismatch", "direct_relation"]
SYNONYM_FILTER_REASONS: tuple[str, ...] = (
    "value_mismatch",
    "value_like",
    "number_mismatch",
    "direct_relation",
)
EMBEDDING_KINDS: tuple[str, ...] = ("entity_profile", "entity_name", "triple_context", "chunk_text")


class Record(BaseModel):
    model_config = ConfigDict(extra="forbid", frozen=True)


class Source(Record):
    source_id: str
    dataset: str
    title: str
    text: str
    text_sha256: str
    record_ids: list[str]


class Sentence(Record):
    sentence_id: str
    source_id: str
    index: int
    start: int
    end: int
    # Not in the spec field list; stored so V01 can compare it with source.text[start:end].
    text: str


class Chunk(Record):
    chunk_id: str
    source_id: str
    start: int
    end: int
    sentence_ids: list[str]
    chunker_version: str
    # Always None: C2 was removed (D-K2-5). Kept only so artifacts built before can still be read.
    context_prefix: str | None = None
    # Not in the spec field list; stored so V01 can compare it with source.text[start:end].
    text: str


class Mention(Record):
    mention_id: str
    source_id: str
    chunk_ids: list[str]
    start: int
    end: int
    surface_form: str
    is_value: bool
    origin: Literal["llm", "recall"]


class RawRelation(Record):
    raw_relation_key: str
    chunk_id: str
    local_relation_id: str
    subject_mention_id: str
    object_mention_id: str
    subject_pronoun: str | None  # pronoun / pointing phrase Qwen replaced at the subject, if any
    object_pronoun: str | None
    subject_from_candidate: bool  # the subject is an earlier name a... (before the chunk)
    object_from_candidate: bool
    subject_is_first_name: bool  # the subject is the candidate "first name of the page" (E8)
    object_is_first_name: bool
    relation_text: str
    llm_quote: str
    evidence_id: str


class Evidence(Record):
    evidence_id: str
    source_id: str
    start: int
    end: int
    text: str
    text_sha256: str
    sentence_ids: list[str]


class Entity(Record):
    entity_id: str
    canonical_name: str
    name_key: str
    aliases: list[str]
    is_value: bool
    normalized_value: str | None
    mention_ids: list[str]
    source_ids: list[str]


class SynonymEdge(Record):
    synonym_id: str
    entity_id_a: str
    entity_id_b: str
    weight: float


class ResolutionEvent(Record):
    event_id: str
    order: int
    mention_id: str
    rule: ResolutionRule
    selected_entity_id: str
    reason: str


class SynonymEvent(Record):
    synonym_id: str
    entity_id_a: str
    entity_id_b: str
    cos: float
    source: Literal["cosine"] = "cosine"
    decision: Literal["LINK", "FILTERED"]
    filter_reason: SynonymFilterReason | None


class Claim(Record):
    claim_id: str
    subject_entity_id: str
    object_entity_id: str
    predicate: str  # first relation_text in order
    predicates: list[str]
    predicate_key: str
    evidence_ids: list[str]
    raw_relation_keys: list[str]
    chunk_ids: list[str]
    llm_quotes: list[str]
    resolved_from: list[str]  # pronouns Qwen replaced at the endpoints, if any


class Embedding(Record):
    embedding_id: str
    owner_id: str
    kind: Literal["entity_profile", "entity_name", "triple_context", "chunk_text"]
    model: str
    revision: str
    representation_version: str
    input_hash: str
    text: str
    dimension: int
    truncated: bool
    status: Literal["GENERATED", "REUSED", "STALE"]


class ErrorRecord(Record):
    """A rejected item or a warning. Errors never stop a build (spec 5.3)."""

    stage: str
    code: str
    level: Literal["error", "warning"] = "error"
    message: str
    source_id: str | None = None
    chunk_id: str | None = None
    ref_id: str | None = None
