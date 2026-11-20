"""Claim lifecycle following the approved Stage 2/3, resolution and judge rules."""

from dataclasses import dataclass
from enum import StrEnum
from hashlib import sha256

from scigraphrag.pipeline.extraction.assertions import ValidatedAssertion, ValidatedQualifier
from scigraphrag.pipeline.extraction.relations import EvidenceSpan, ValidatedRelation
from scigraphrag.pipeline.extraction.validation import ValidationFinding, ValidationResult
from scigraphrag.pipeline.resolution.hybrid import ResolutionEvent, ResolutionStatus

GRAMMAR_WEIGHT = 0.15
ATTRIBUTION_WEIGHT = 0.25
EVIDENCE_WEIGHT = 0.35
CONTEXT_WEIGHT = 0.25


class ClaimStatus(StrEnum):
    ACCEPTED = "ACCEPTED"
    NEEDS_REVIEW = "NEEDS_REVIEW"


@dataclass(frozen=True, slots=True)
class AssembledClaim:
    claim_id: str
    source_id: str
    chunk_id: str
    relation_id: str
    subject_entity_id: str
    object_entity_id: str
    predicate: str
    original_relation_phrase: str
    polarity: str
    modality: str
    assertion_kind: str
    context_clause: str
    qualifiers: tuple[ValidatedQualifier, ...]
    evidence: EvidenceSpan
    subject_resolution_status: ResolutionStatus
    object_resolution_status: ResolutionStatus


@dataclass(frozen=True, slots=True)
class JudgeOutput:
    claim_id: str
    grammar: float
    attribution: float
    evidence: float
    context: float
    reason: str
    grounded_quote: str


@dataclass(frozen=True, slots=True)
class JudgeAssessment:
    claim_id: str
    grammar: float
    attribution: float
    evidence: float
    context: float
    quality: float
    reason: str
    grounded_quote: str


@dataclass(frozen=True, slots=True)
class ScientificClaim:
    assembled: AssembledClaim
    judge: JudgeAssessment
    status: ClaimStatus
    valid: bool
    active: bool

    @property
    def eligible(self) -> bool:
        return is_eligible(self)


def assemble_claims(
    *,
    source_id: str,
    relations: tuple[ValidatedRelation, ...],
    assertions: tuple[ValidatedAssertion, ...],
    resolutions: tuple[ResolutionEvent, ...],
) -> ValidationResult[AssembledClaim]:
    """Join only validated Stage 2/3 output after endpoint resolution."""
    assertions_by_relation: dict[str, list[ValidatedAssertion]] = {}
    for assertion in assertions:
        assertions_by_relation.setdefault(assertion.relation_id, []).append(assertion)
    resolution_by_mention = {event.mention_id: event for event in resolutions}
    accepted: list[AssembledClaim] = []
    rejected: list[ValidationFinding] = []

    if not source_id.strip():
        raise ValueError("source_id must not be blank")
    for relation in relations:
        relation_assertions = assertions_by_relation.get(relation.relation_id, [])
        if not relation_assertions:
            rejected.append(
                _finding(
                    relation.relation_id,
                    "missing_stage_3_assertion",
                    "relation has no accepted Stage 3 assertion and cannot become a Claim",
                )
            )
            continue
        subject = resolution_by_mention.get(relation.subject_mention_id)
        object_ = resolution_by_mention.get(relation.object_mention_id)
        if subject is None or object_ is None:
            rejected.append(
                _finding(
                    relation.relation_id,
                    "missing_resolution",
                    "both relation mentions require a ResolutionEvent",
                )
            )
            continue
        for assertion in sorted(relation_assertions, key=lambda item: item.context_index):
            identity = (
                f"{source_id}:{relation.chunk_id}:{assertion.context_index}:"
                f"{relation.relation_id}:{subject.canonical_entity_id}:{object_.canonical_entity_id}"
            )
            accepted.append(
                AssembledClaim(
                    claim_id=_digest(identity),
                    source_id=source_id,
                    chunk_id=relation.chunk_id,
                    relation_id=relation.relation_id,
                    subject_entity_id=subject.canonical_entity_id,
                    object_entity_id=object_.canonical_entity_id,
                    predicate=relation.predicate,
                    original_relation_phrase=relation.original_relation_phrase,
                    polarity=assertion.polarity,
                    modality=assertion.modality,
                    assertion_kind=assertion.assertion_kind,
                    context_clause=assertion.context_clause,
                    qualifiers=assertion.qualifiers,
                    evidence=relation.evidence,
                    subject_resolution_status=subject.status,
                    object_resolution_status=object_.status,
                )
            )
    return ValidationResult(tuple(accepted), tuple(rejected))


def validate_judge_output(
    claim: AssembledClaim,
    output: JudgeOutput,
    *,
    source_text: str,
) -> JudgeAssessment:
    """Validate a model judge result and calculate Q; never synthesize defaults."""
    if output.claim_id != claim.claim_id:
        raise ValueError("judge claim_id does not match the assembled Claim")
    values = (output.grammar, output.attribution, output.evidence, output.context)
    if any(not 0.0 <= value <= 1.0 for value in values):
        raise ValueError("judge G/A/E/C values must be within [0, 1]")
    if not output.reason.strip():
        raise ValueError("judge reason must not be blank")
    if not output.grounded_quote or output.grounded_quote not in source_text:
        raise ValueError("judge grounded_quote must exist in immutable source text")
    quality = (
        GRAMMAR_WEIGHT * output.grammar
        + ATTRIBUTION_WEIGHT * output.attribution
        + EVIDENCE_WEIGHT * output.evidence
        + CONTEXT_WEIGHT * output.context
    )
    return JudgeAssessment(
        claim_id=output.claim_id,
        grammar=output.grammar,
        attribution=output.attribution,
        evidence=output.evidence,
        context=output.context,
        quality=quality,
        reason=output.reason.strip(),
        grounded_quote=output.grounded_quote,
    )


def finalize_claim(claim: AssembledClaim, judge: JudgeAssessment) -> ScientificClaim:
    """Map a schema-valid judged Claim to product status and activity."""
    if judge.claim_id != claim.claim_id:
        raise ValueError("judge assessment does not belong to the Claim")
    requires_review = (
        claim.polarity == "UNKNOWN"
        or claim.assertion_kind == "REVIEW_REQUIRED"
        or claim.subject_resolution_status is ResolutionStatus.REVIEW_REQUIRED
        or claim.object_resolution_status is ResolutionStatus.REVIEW_REQUIRED
    )
    status = ClaimStatus.NEEDS_REVIEW if requires_review else ClaimStatus.ACCEPTED
    return ScientificClaim(
        assembled=claim,
        judge=judge,
        status=status,
        valid=True,
        active=not requires_review,
    )


def is_eligible(claim: ScientificClaim) -> bool:
    """Eligible = Accepted AND Valid AND Active AND HasEvidence."""
    return (
        claim.status is ClaimStatus.ACCEPTED
        and claim.valid
        and claim.active
        and bool(claim.assembled.evidence.quote)
    )


def _finding(item_id: str, code: str, message: str) -> ValidationFinding:
    return ValidationFinding(stage="claim_assembly", item_id=item_id, code=code, message=message)


def _digest(value: str) -> str:
    return sha256(value.encode("utf-8")).hexdigest()
