import json
from pathlib import Path

import pytest

from scigraphrag.pipeline.extraction.mentions import ValidatedMention
from scigraphrag.pipeline.normalization.entities import normalize_entity_name
from scigraphrag.pipeline.resolution.hybrid import (
    ResolutionCandidate,
    ResolutionStatus,
    resolution_score,
    resolve_mention,
)

_GOLDEN = json.loads(
    (Path(__file__).parents[1] / "fixtures" / "ai301_golden.json").read_text(encoding="utf-8")
)


def _mention(surface: str = "Acetylsalicylic acid") -> ValidatedMention:
    return ValidatedMention(
        mention_id="mention-1",
        proposal_id="m1",
        chunk_id="chunk-1",
        surface=surface,
        entity_type="DRUG",
        start_offset=0,
        end_offset=len(surface),
        absolute_start_offset=100,
        absolute_end_offset=100 + len(surface),
        repaired_span=False,
        sha256="a" * 64,
    )


def _candidate(
    entity_id: str,
    score: float,
    *,
    name: str = "Other drug",
    aliases: tuple[str, ...] = (),
) -> ResolutionCandidate:
    return ResolutionCandidate(
        entity_id=entity_id,
        canonical_name=name,
        aliases=aliases,
        entity_type="DRUG",
        name_score=score,
        type_score=score,
        relation_score=score,
        neighbor_score=score,
    )


@pytest.mark.unit
def test_normalization_golden_regression() -> None:
    for case in _GOLDEN["normalization"]:
        assert normalize_entity_name(case["input"]) == case["expected"]


@pytest.mark.unit
def test_resolution_formula_golden_regression() -> None:
    fixture = _GOLDEN["resolutionFormula"]
    features = fixture["features"]
    candidate = ResolutionCandidate(
        entity_id="entity-1",
        canonical_name="Candidate",
        aliases=(),
        entity_type="DRUG",
        name_score=features["name"],
        type_score=features["type"],
        relation_score=features["relation"],
        neighbor_score=features["neighbor"],
    )

    assert resolution_score(candidate) == pytest.approx(fixture["expected"])


@pytest.mark.unit
def test_unique_exact_compatible_name_confirms_without_score_threshold() -> None:
    result = resolve_mention(
        _mention(),
        (
            ResolutionCandidate(
                entity_id="aspirin",
                canonical_name="Aspirin",
                aliases=("Acetylsalicylic   acid",),
                entity_type="DRUG",
                name_score=0.1,
                type_score=0.1,
                relation_score=0.1,
                neighbor_score=0.1,
            ),
        ),
        scope_id="project-1:build-1",
        configuration_id="hybrid-v1",
    )

    assert result.status is ResolutionStatus.CONFIRMED
    assert result.canonical_entity_id == "aspirin"
    assert result.rationale == "unique_exact_compatible_name_and_type"


@pytest.mark.unit
def test_score_and_margin_boundaries_are_conservative() -> None:
    confirmed = resolve_mention(
        _mention(),
        (_candidate("top", 0.86), _candidate("second", 0.78)),
        scope_id="scope",
        configuration_id="hybrid-v1",
    )
    low_margin = resolve_mention(
        _mention(),
        (_candidate("top", 0.86), _candidate("second", 0.79)),
        scope_id="scope",
        configuration_id="hybrid-v1",
    )
    review = resolve_mention(
        _mention(),
        (_candidate("top", 0.64), _candidate("second", 0.40)),
        scope_id="scope",
        configuration_id="hybrid-v1",
    )
    abstain = resolve_mention(
        _mention(),
        (_candidate("top", 0.639),),
        scope_id="scope",
        configuration_id="hybrid-v1",
    )

    assert confirmed.status is ResolutionStatus.CONFIRMED
    assert low_margin.status is ResolutionStatus.REVIEW_REQUIRED
    assert low_margin.canonical_entity_id != "top"
    assert low_margin.selected_candidate_id == "top"
    assert review.status is ResolutionStatus.REVIEW_REQUIRED
    assert abstain.status is ResolutionStatus.ABSTAIN
    assert abstain.selected_candidate_id is None


@pytest.mark.unit
def test_ambiguous_exact_name_requires_review_and_does_not_auto_merge() -> None:
    candidates = (
        _candidate("candidate-a", 0.9, name="Acetylsalicylic acid"),
        _candidate("candidate-b", 0.8, name="Acetylsalicylic acid"),
    )

    first = resolve_mention(_mention(), candidates, scope_id="scope", configuration_id="hybrid-v1")
    second = resolve_mention(_mention(), candidates, scope_id="scope", configuration_id="hybrid-v1")

    assert first.status is ResolutionStatus.REVIEW_REQUIRED
    assert first.canonical_entity_id not in {"candidate-a", "candidate-b"}
    assert first.canonical_entity_id == second.canonical_entity_id
    assert first.rationale == "ambiguous_exact_name"


@pytest.mark.unit
def test_resolution_feature_ranges_are_validated() -> None:
    with pytest.raises(ValueError, match="within"):
        _candidate("bad", 1.01)
