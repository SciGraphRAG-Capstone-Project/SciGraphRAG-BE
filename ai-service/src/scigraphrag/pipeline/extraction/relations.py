"""Stage 2 relation and exact-evidence validation."""

from collections.abc import Callable
from dataclasses import dataclass
from hashlib import sha256

from scigraphrag.pipeline.chunking.artifact import ScientificChunk
from scigraphrag.pipeline.extraction.mentions import ValidatedMention
from scigraphrag.pipeline.extraction.validation import ValidationFinding, ValidationResult

RelationPolicy = Callable[["RelationProposal", ValidatedMention, ValidatedMention], str | None]


@dataclass(frozen=True, slots=True)
class RelationProposal:
    relation_id: str
    subject_mention_id: str
    predicate: str
    object_mention_id: str
    original_relation_phrase: str
    evidence_quote: str


@dataclass(frozen=True, slots=True)
class EvidenceSpan:
    evidence_id: str
    chunk_id: str
    quote: str
    start_offset: int
    end_offset: int
    absolute_start_offset: int
    absolute_end_offset: int
    sha256: str


@dataclass(frozen=True, slots=True)
class ValidatedRelation:
    relation_id: str
    chunk_id: str
    subject_mention_id: str
    object_mention_id: str
    predicate: str
    original_relation_phrase: str
    evidence: EvidenceSpan


def validate_relations(
    chunk: ScientificChunk,
    mentions: tuple[ValidatedMention, ...],
    proposals: tuple[RelationProposal, ...],
    *,
    relation_policy: RelationPolicy | None = None,
) -> ValidationResult[ValidatedRelation]:
    """Validate Stage 2 output without inventing deferred directionality policy.

    ``relation_policy`` is the replaceable Domain-Ontology/benchmark validator.
    Returning a message rejects only that relation. No default product direction
    rule is embedded while KG-20 remains deferred.
    """
    by_proposal_id = {mention.proposal_id: mention for mention in mentions}
    accepted: list[ValidatedRelation] = []
    rejected: list[ValidationFinding] = []
    seen_relation_ids: set[str] = set()

    for proposal in proposals:
        item_id = proposal.relation_id or "<blank>"
        if not proposal.relation_id.strip():
            rejected.append(_finding(item_id, "blank_relation_id", "relation_id must not be blank"))
            continue
        if proposal.relation_id in seen_relation_ids:
            rejected.append(
                _finding(
                    item_id, "duplicate_relation_id", "relation_id must be unique in the chunk"
                )
            )
            continue
        seen_relation_ids.add(proposal.relation_id)
        subject = by_proposal_id.get(proposal.subject_mention_id)
        object_ = by_proposal_id.get(proposal.object_mention_id)
        if subject is None or object_ is None:
            rejected.append(
                _finding(
                    item_id,
                    "unknown_endpoint",
                    "subject and object must reference accepted Stage 1 mentions",
                )
            )
            continue
        if subject.mention_id == object_.mention_id:
            rejected.append(
                _finding(item_id, "identical_endpoints", "relation endpoints must be different")
            )
            continue
        if subject.chunk_id != chunk.chunk_id or object_.chunk_id != chunk.chunk_id:
            rejected.append(
                _finding(item_id, "scope_mismatch", "relation endpoints must belong to this chunk")
            )
            continue
        if not proposal.predicate.strip() or not proposal.original_relation_phrase.strip():
            rejected.append(
                _finding(
                    item_id,
                    "blank_relation_wording",
                    "predicate and original_relation_phrase must not be blank",
                )
            )
            continue
        if relation_policy is not None:
            policy_error = relation_policy(proposal, subject, object_)
            if policy_error is not None:
                rejected.append(_finding(item_id, "relation_policy_issue", policy_error))
                continue

        evidence = _evidence_span(chunk, proposal)
        if isinstance(evidence, ValidationFinding):
            rejected.append(evidence)
            continue
        accepted.append(
            ValidatedRelation(
                relation_id=proposal.relation_id,
                chunk_id=chunk.chunk_id,
                subject_mention_id=subject.mention_id,
                object_mention_id=object_.mention_id,
                predicate=proposal.predicate.strip(),
                original_relation_phrase=proposal.original_relation_phrase.strip(),
                evidence=evidence,
            )
        )

    return ValidationResult(tuple(accepted), tuple(rejected))


def _evidence_span(
    chunk: ScientificChunk,
    proposal: RelationProposal,
) -> EvidenceSpan | ValidationFinding:
    if not proposal.evidence_quote:
        return _finding(
            proposal.relation_id,
            "blank_evidence_quote",
            "evidence_quote must not be empty",
        )
    positions = _occurrences(chunk.text, proposal.evidence_quote)
    if len(positions) != 1:
        code = "missing_evidence_quote" if not positions else "ambiguous_evidence_quote"
        return _finding(
            proposal.relation_id,
            code,
            "evidence_quote must occur exactly once in the immutable chunk",
        )
    start = positions[0]
    end = start + len(proposal.evidence_quote)
    absolute_start = chunk.start_offset + start
    absolute_end = chunk.start_offset + end
    quote_hash = _digest(proposal.evidence_quote)
    identity = f"{chunk.chunk_id}:{absolute_start}:{absolute_end}:{quote_hash}"
    return EvidenceSpan(
        evidence_id=_digest(identity),
        chunk_id=chunk.chunk_id,
        quote=proposal.evidence_quote,
        start_offset=start,
        end_offset=end,
        absolute_start_offset=absolute_start,
        absolute_end_offset=absolute_end,
        sha256=quote_hash,
    )


def _occurrences(text: str, value: str) -> tuple[int, ...]:
    positions: list[int] = []
    cursor = 0
    while True:
        position = text.find(value, cursor)
        if position < 0:
            return tuple(positions)
        positions.append(position)
        cursor = position + 1


def _finding(item_id: str, code: str, message: str) -> ValidationFinding:
    return ValidationFinding(stage="stage_2", item_id=item_id, code=code, message=message)


def _digest(value: str) -> str:
    return sha256(value.encode("utf-8")).hexdigest()
