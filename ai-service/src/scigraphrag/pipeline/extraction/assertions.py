"""Stage 3 context, qualifier and assertion validation."""

from dataclasses import dataclass
from hashlib import sha256

from scigraphrag.pipeline.chunking.artifact import ScientificChunk
from scigraphrag.pipeline.extraction.relations import ValidatedRelation
from scigraphrag.pipeline.extraction.validation import ValidationFinding, ValidationResult


@dataclass(frozen=True, slots=True)
class AssertionSchema:
    """Versioned enum allowlists supplied by the pinned extraction configuration."""

    polarities: frozenset[str]
    modalities: frozenset[str]
    assertion_kinds: frozenset[str]

    def __post_init__(self) -> None:
        if not self.polarities or not self.modalities or not self.assertion_kinds:
            raise ValueError("assertion schema allowlists must not be empty")


@dataclass(frozen=True, slots=True)
class QualifierProposal:
    name: str
    value: str
    evidence_quote: str


@dataclass(frozen=True, slots=True)
class AssertionProposal:
    relation_id: str
    original_relation_phrase: str
    context_index: int
    context_clause: str
    polarity: str
    modality: str
    assertion_kind: str
    qualifiers: tuple[QualifierProposal, ...]
    supporting_quotes: tuple[str, ...]


@dataclass(frozen=True, slots=True)
class ValidatedQualifier:
    name: str
    value: str
    evidence_quote: str
    absolute_start_offset: int
    absolute_end_offset: int
    sha256: str


@dataclass(frozen=True, slots=True)
class ValidatedAssertion:
    assertion_id: str
    relation_id: str
    chunk_id: str
    context_index: int
    context_clause: str
    polarity: str
    modality: str
    assertion_kind: str
    qualifiers: tuple[ValidatedQualifier, ...]
    supporting_quotes: tuple[str, ...]


def validate_assertions(
    chunk: ScientificChunk,
    relations: tuple[ValidatedRelation, ...],
    proposals: tuple[AssertionProposal, ...],
    *,
    schema: AssertionSchema,
) -> ValidationResult[ValidatedAssertion]:
    """Validate Stage 3 output; absent/invalid output never produces a Claim."""
    relation_by_id = {relation.relation_id: relation for relation in relations}
    accepted: list[ValidatedAssertion] = []
    rejected: list[ValidationFinding] = []
    seen_keys: set[tuple[str, int]] = set()

    for proposal in proposals:
        item_id = proposal.relation_id or "<blank>"
        relation = relation_by_id.get(proposal.relation_id)
        if relation is None:
            rejected.append(
                _finding(
                    item_id,
                    "unknown_relation",
                    "relation_id must reference accepted Stage 2 output",
                )
            )
            continue
        key = (proposal.relation_id, proposal.context_index)
        if proposal.context_index < 0:
            rejected.append(
                _finding(item_id, "invalid_context_index", "context_index must be non-negative")
            )
            continue
        if key in seen_keys:
            rejected.append(
                _finding(
                    item_id, "duplicate_assertion", "relation/context assertion must be unique"
                )
            )
            continue
        seen_keys.add(key)
        if proposal.original_relation_phrase != relation.original_relation_phrase:
            rejected.append(
                _finding(
                    item_id,
                    "relation_wording_mismatch",
                    "Stage 3 must preserve the validated Stage 2 relation wording",
                )
            )
            continue
        if not proposal.context_clause.strip():
            rejected.append(_finding(item_id, "blank_context", "context_clause must not be blank"))
            continue
        enum_error = _enum_error(proposal, schema)
        if enum_error is not None:
            rejected.append(_finding(item_id, "invalid_assertion_enum", enum_error))
            continue
        if not proposal.supporting_quotes:
            rejected.append(
                _finding(item_id, "missing_support", "at least one supporting quote is required")
            )
            continue
        if any(_unique_position(chunk.text, quote) is None for quote in proposal.supporting_quotes):
            rejected.append(
                _finding(
                    item_id,
                    "invalid_support_quote",
                    "each supporting quote must occur exactly once in the immutable chunk",
                )
            )
            continue

        qualifiers = _validated_qualifiers(chunk, proposal)
        if isinstance(qualifiers, ValidationFinding):
            rejected.append(qualifiers)
            continue
        identity = (
            f"{chunk.chunk_id}:{proposal.context_index}:{proposal.relation_id}:"
            f"{proposal.context_clause}"
        )
        accepted.append(
            ValidatedAssertion(
                assertion_id=_digest(identity),
                relation_id=proposal.relation_id,
                chunk_id=chunk.chunk_id,
                context_index=proposal.context_index,
                context_clause=proposal.context_clause.strip(),
                polarity=proposal.polarity,
                modality=proposal.modality,
                assertion_kind=proposal.assertion_kind,
                qualifiers=qualifiers,
                supporting_quotes=proposal.supporting_quotes,
            )
        )

    return ValidationResult(tuple(accepted), tuple(rejected))


def _enum_error(proposal: AssertionProposal, schema: AssertionSchema) -> str | None:
    if proposal.polarity not in schema.polarities:
        return "polarity is not allowed by the extraction configuration"
    if proposal.modality not in schema.modalities:
        return "modality is not allowed by the extraction configuration"
    if proposal.assertion_kind not in schema.assertion_kinds:
        return "assertion_kind is not allowed by the extraction configuration"
    return None


def _validated_qualifiers(
    chunk: ScientificChunk,
    proposal: AssertionProposal,
) -> tuple[ValidatedQualifier, ...] | ValidationFinding:
    validated: list[ValidatedQualifier] = []
    for qualifier in proposal.qualifiers:
        if not qualifier.name.strip() or not qualifier.value.strip():
            return _finding(
                proposal.relation_id,
                "blank_qualifier",
                "qualifier name and value must not be blank",
            )
        position = _unique_position(chunk.text, qualifier.evidence_quote)
        if position is None:
            return _finding(
                proposal.relation_id,
                "invalid_qualifier_evidence",
                "qualifier evidence must occur exactly once in the immutable chunk",
            )
        absolute_start = chunk.start_offset + position
        absolute_end = absolute_start + len(qualifier.evidence_quote)
        validated.append(
            ValidatedQualifier(
                name=qualifier.name.strip(),
                value=qualifier.value.strip(),
                evidence_quote=qualifier.evidence_quote,
                absolute_start_offset=absolute_start,
                absolute_end_offset=absolute_end,
                sha256=_digest(qualifier.evidence_quote),
            )
        )
    return tuple(validated)


def _unique_position(text: str, quote: str) -> int | None:
    if not quote:
        return None
    first = text.find(quote)
    if first < 0 or text.find(quote, first + 1) >= 0:
        return None
    return first


def _finding(item_id: str, code: str, message: str) -> ValidationFinding:
    return ValidationFinding(stage="stage_3", item_id=item_id, code=code, message=message)


def _digest(value: str) -> str:
    return sha256(value.encode("utf-8")).hexdigest()
