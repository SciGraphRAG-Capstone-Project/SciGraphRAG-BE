"""Official conservative HYBRID_NEO4J resolution formula and thresholds."""

from dataclasses import dataclass
from enum import StrEnum
from hashlib import sha256

from scigraphrag.pipeline.extraction.mentions import ValidatedMention
from scigraphrag.pipeline.normalization.entities import normalize_entity_name

NAME_WEIGHT = 0.55
TYPE_WEIGHT = 0.15
RELATION_WEIGHT = 0.20
NEIGHBOR_WEIGHT = 0.10
CONFIRMED_THRESHOLD = 0.86
REVIEW_THRESHOLD = 0.64
CONFIRMED_MARGIN = 0.08


class ResolutionStatus(StrEnum):
    CONFIRMED = "CONFIRMED"
    REVIEW_REQUIRED = "REVIEW_REQUIRED"
    ABSTAIN = "ABSTAIN"


@dataclass(frozen=True, slots=True)
class ResolutionCandidate:
    entity_id: str
    canonical_name: str
    aliases: tuple[str, ...]
    entity_type: str
    name_score: float
    type_score: float
    relation_score: float
    neighbor_score: float

    def __post_init__(self) -> None:
        if not self.entity_id.strip() or not self.canonical_name.strip():
            raise ValueError("candidate identity and canonical_name must not be blank")
        if not self.entity_type.strip():
            raise ValueError("candidate entity_type must not be blank")
        for value in (
            self.name_score,
            self.type_score,
            self.relation_score,
            self.neighbor_score,
        ):
            if not 0.0 <= value <= 1.0:
                raise ValueError("resolution features must be within [0, 1]")


@dataclass(frozen=True, slots=True)
class ResolutionEvent:
    mention_id: str
    canonical_entity_id: str
    selected_candidate_id: str | None
    status: ResolutionStatus
    score: float | None
    margin: float | None
    normalized_surface: str
    rationale: str
    configuration_id: str


def resolution_score(candidate: ResolutionCandidate) -> float:
    """Calculate S_resolve without calibration or hidden thresholds."""
    return (
        NAME_WEIGHT * candidate.name_score
        + TYPE_WEIGHT * candidate.type_score
        + RELATION_WEIGHT * candidate.relation_score
        + NEIGHBOR_WEIGHT * candidate.neighbor_score
    )


def resolve_mention(
    mention: ValidatedMention,
    candidates: tuple[ResolutionCandidate, ...],
    *,
    scope_id: str,
    configuration_id: str,
) -> ResolutionEvent:
    """Resolve a mention conservatively and retain an auditable event.

    REVIEW_REQUIRED gets a stable provisional entity rather than auto-merging the
    mention into the top candidate. ABSTAIN creates a new scoped entity and is not
    an invalid extraction outcome.
    """
    if not scope_id.strip() or not configuration_id.strip():
        raise ValueError("scope_id and configuration_id must not be blank")
    normalized_surface = normalize_entity_name(mention.surface)
    provisional_id = _new_entity_id(scope_id, mention)
    exact_matches = tuple(
        candidate
        for candidate in candidates
        if _is_exact_compatible(normalized_surface, mention.entity_type, candidate)
    )
    if len(exact_matches) == 1:
        candidate = exact_matches[0]
        return ResolutionEvent(
            mention_id=mention.mention_id,
            canonical_entity_id=candidate.entity_id,
            selected_candidate_id=candidate.entity_id,
            status=ResolutionStatus.CONFIRMED,
            score=resolution_score(candidate),
            margin=None,
            normalized_surface=normalized_surface,
            rationale="unique_exact_compatible_name_and_type",
            configuration_id=configuration_id,
        )
    if len(exact_matches) > 1:
        top = _ranked(exact_matches)[0]
        return ResolutionEvent(
            mention_id=mention.mention_id,
            canonical_entity_id=provisional_id,
            selected_candidate_id=top[1].entity_id,
            status=ResolutionStatus.REVIEW_REQUIRED,
            score=top[0],
            margin=_margin(_ranked(exact_matches)),
            normalized_surface=normalized_surface,
            rationale="ambiguous_exact_name",
            configuration_id=configuration_id,
        )

    ranked = _ranked(candidates)
    if not ranked:
        return _abstain(mention, provisional_id, normalized_surface, configuration_id, None)
    top_score, top_candidate = ranked[0]
    margin = _margin(ranked)
    if top_score >= CONFIRMED_THRESHOLD and margin >= CONFIRMED_MARGIN:
        return ResolutionEvent(
            mention_id=mention.mention_id,
            canonical_entity_id=top_candidate.entity_id,
            selected_candidate_id=top_candidate.entity_id,
            status=ResolutionStatus.CONFIRMED,
            score=top_score,
            margin=margin,
            normalized_surface=normalized_surface,
            rationale="score_and_margin_confirmed",
            configuration_id=configuration_id,
        )
    if top_score >= REVIEW_THRESHOLD:
        return ResolutionEvent(
            mention_id=mention.mention_id,
            canonical_entity_id=provisional_id,
            selected_candidate_id=top_candidate.entity_id,
            status=ResolutionStatus.REVIEW_REQUIRED,
            score=top_score,
            margin=margin,
            normalized_surface=normalized_surface,
            rationale="candidate_requires_review",
            configuration_id=configuration_id,
        )
    return _abstain(
        mention,
        provisional_id,
        normalized_surface,
        configuration_id,
        top_score,
    )


def _is_exact_compatible(
    normalized_surface: str,
    mention_type: str,
    candidate: ResolutionCandidate,
) -> bool:
    names = (candidate.canonical_name, *candidate.aliases)
    return candidate.entity_type == mention_type and normalized_surface in {
        normalize_entity_name(name) for name in names
    }


def _ranked(
    candidates: tuple[ResolutionCandidate, ...],
) -> tuple[tuple[float, ResolutionCandidate], ...]:
    return tuple(
        sorted(
            ((resolution_score(candidate), candidate) for candidate in candidates),
            key=lambda item: (-item[0], item[1].entity_id),
        )
    )


def _margin(ranked: tuple[tuple[float, ResolutionCandidate], ...]) -> float:
    if len(ranked) < 2:
        return ranked[0][0] if ranked else 0.0
    return ranked[0][0] - ranked[1][0]


def _abstain(
    mention: ValidatedMention,
    provisional_id: str,
    normalized_surface: str,
    configuration_id: str,
    score: float | None,
) -> ResolutionEvent:
    return ResolutionEvent(
        mention_id=mention.mention_id,
        canonical_entity_id=provisional_id,
        selected_candidate_id=None,
        status=ResolutionStatus.ABSTAIN,
        score=score,
        margin=None,
        normalized_surface=normalized_surface,
        rationale="no_sufficient_candidate_create_scoped_entity",
        configuration_id=configuration_id,
    )


def _new_entity_id(scope_id: str, mention: ValidatedMention) -> str:
    identity = (
        f"{scope_id}:{mention.chunk_id}:{mention.mention_id}:"
        f"{normalize_entity_name(mention.surface)}:{mention.entity_type}"
    )
    return sha256(identity.encode("utf-8")).hexdigest()
