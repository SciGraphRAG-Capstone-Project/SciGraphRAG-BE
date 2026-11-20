"""Stage 1 entity-mention validation with exact, repairable source spans."""

from dataclasses import dataclass
from hashlib import sha256

from scigraphrag.pipeline.chunking.artifact import ScientificChunk
from scigraphrag.pipeline.extraction.validation import ValidationFinding, ValidationResult


@dataclass(frozen=True, slots=True)
class MentionProposal:
    mention_id: str
    surface: str
    entity_type: str
    start_offset: int
    end_offset: int


@dataclass(frozen=True, slots=True)
class ValidatedMention:
    mention_id: str
    proposal_id: str
    chunk_id: str
    surface: str
    entity_type: str
    start_offset: int
    end_offset: int
    absolute_start_offset: int
    absolute_end_offset: int
    repaired_span: bool
    sha256: str


def validate_mentions(
    chunk: ScientificChunk,
    proposals: tuple[MentionProposal, ...],
) -> ValidationResult[ValidatedMention]:
    """Validate Stage 1 output and isolate invalid mentions.

    Proposal offsets are chunk-local. A mismatched span is repaired only when the
    exact surface has one unambiguous occurrence in the immutable chunk text.
    """
    accepted: list[ValidatedMention] = []
    rejected: list[ValidationFinding] = []
    seen_proposal_ids: set[str] = set()
    seen_stable_ids: set[str] = set()

    for proposal in proposals:
        item_id = proposal.mention_id or "<blank>"
        if not proposal.mention_id.strip():
            rejected.append(_finding(item_id, "blank_mention_id", "mention_id must not be blank"))
            continue
        if proposal.mention_id in seen_proposal_ids:
            rejected.append(
                _finding(item_id, "duplicate_mention_id", "mention_id must be unique in the chunk")
            )
            continue
        seen_proposal_ids.add(proposal.mention_id)
        if not proposal.surface:
            rejected.append(_finding(item_id, "blank_surface", "surface must not be empty"))
            continue
        if not proposal.entity_type.strip():
            rejected.append(_finding(item_id, "blank_entity_type", "entity_type must not be blank"))
            continue

        start, end = proposal.start_offset, proposal.end_offset
        repaired = False
        proposed_span_is_valid = 0 <= start < end <= len(chunk.text)
        if not proposed_span_is_valid or chunk.text[start:end] != proposal.surface:
            occurrences = _occurrences(chunk.text, proposal.surface)
            if len(occurrences) != 1:
                rejected.append(
                    _finding(
                        item_id,
                        "surface_span_mismatch",
                        "surface does not match its span and cannot be repaired unambiguously",
                    )
                )
                continue
            start = occurrences[0]
            end = start + len(proposal.surface)
            repaired = True

        absolute_start = chunk.start_offset + start
        absolute_end = chunk.start_offset + end
        identity = (
            f"{chunk.chunk_id}:{start}:{end}:{absolute_start}:{absolute_end}:{proposal.surface}"
        )
        stable_id = _digest(identity)
        if stable_id in seen_stable_ids:
            rejected.append(
                _finding(
                    item_id, "duplicate_mention_span", "the same source mention was proposed twice"
                )
            )
            continue
        seen_stable_ids.add(stable_id)
        accepted.append(
            ValidatedMention(
                mention_id=stable_id,
                proposal_id=proposal.mention_id,
                chunk_id=chunk.chunk_id,
                surface=proposal.surface,
                entity_type=proposal.entity_type.strip(),
                start_offset=start,
                end_offset=end,
                absolute_start_offset=absolute_start,
                absolute_end_offset=absolute_end,
                repaired_span=repaired,
                sha256=_digest(proposal.surface),
            )
        )

    return ValidationResult(tuple(accepted), tuple(rejected))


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
    return ValidationFinding(stage="stage_1", item_id=item_id, code=code, message=message)


def _digest(value: str) -> str:
    return sha256(value.encode("utf-8")).hexdigest()
