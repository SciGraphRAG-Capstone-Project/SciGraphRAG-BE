import json
from dataclasses import replace
from pathlib import Path

import pytest

from scigraphrag.pipeline.claims.lifecycle import (
    AssembledClaim,
    ClaimStatus,
    JudgeOutput,
    assemble_claims,
    finalize_claim,
    validate_judge_output,
)
from scigraphrag.pipeline.extraction.assertions import ValidatedAssertion
from scigraphrag.pipeline.extraction.relations import EvidenceSpan, ValidatedRelation
from scigraphrag.pipeline.resolution.hybrid import ResolutionEvent, ResolutionStatus

_GOLDEN = json.loads(
    (Path(__file__).parents[1] / "fixtures" / "ai301_golden.json").read_text(encoding="utf-8")
)
_QUOTE = "Aspirin reduces fever by 20% in adults."


def _relation() -> ValidatedRelation:
    return ValidatedRelation(
        relation_id="r1",
        chunk_id="chunk-1",
        subject_mention_id="mention-subject",
        object_mention_id="mention-object",
        predicate="REDUCES",
        original_relation_phrase="reduces",
        evidence=EvidenceSpan(
            evidence_id="evidence-1",
            chunk_id="chunk-1",
            quote=_QUOTE,
            start_offset=0,
            end_offset=len(_QUOTE),
            absolute_start_offset=100,
            absolute_end_offset=100 + len(_QUOTE),
            sha256="a" * 64,
        ),
    )


def _assertion(
    *, polarity: str = "POSITIVE", assertion_kind: str = "FACTUAL"
) -> ValidatedAssertion:
    return ValidatedAssertion(
        assertion_id="assertion-1",
        relation_id="r1",
        chunk_id="chunk-1",
        context_index=0,
        context_clause="Observed in adults.",
        polarity=polarity,
        modality="ASSERTED",
        assertion_kind=assertion_kind,
        qualifiers=(),
        supporting_quotes=(_QUOTE,),
    )


def _resolution(mention_id: str, entity_id: str) -> ResolutionEvent:
    return ResolutionEvent(
        mention_id=mention_id,
        canonical_entity_id=entity_id,
        selected_candidate_id=entity_id,
        status=ResolutionStatus.CONFIRMED,
        score=0.9,
        margin=0.1,
        normalized_surface=entity_id,
        rationale="score_and_margin_confirmed",
        configuration_id="hybrid-v1",
    )


def _assembled(
    *,
    assertion: ValidatedAssertion | None = None,
    subject_resolution: ResolutionEvent | None = None,
) -> AssembledClaim:
    result = assemble_claims(
        source_id="source-1",
        relations=(_relation(),),
        assertions=(assertion or _assertion(),),
        resolutions=(
            subject_resolution or _resolution("mention-subject", "aspirin"),
            _resolution("mention-object", "fever"),
        ),
    )
    assert result.rejected == ()
    return result.accepted[0]


@pytest.mark.unit
def test_claim_assembly_requires_stage_3_and_both_resolution_events() -> None:
    missing_assertion = assemble_claims(
        source_id="source-1",
        relations=(_relation(),),
        assertions=(),
        resolutions=(),
    )
    missing_resolution = assemble_claims(
        source_id="source-1",
        relations=(_relation(),),
        assertions=(_assertion(),),
        resolutions=(_resolution("mention-subject", "aspirin"),),
    )

    assert missing_assertion.accepted == ()
    assert missing_assertion.rejected[0].code == "missing_stage_3_assertion"
    assert missing_resolution.accepted == ()
    assert missing_resolution.rejected[0].code == "missing_resolution"


@pytest.mark.unit
def test_claim_assembly_keeps_each_context_as_an_independent_claim() -> None:
    second_assertion = replace(
        _assertion(),
        assertion_id="assertion-2",
        context_index=1,
        context_clause="Observed in a second experimental context.",
    )
    result = assemble_claims(
        source_id="source-1",
        relations=(_relation(),),
        assertions=(second_assertion, _assertion()),
        resolutions=(
            _resolution("mention-subject", "aspirin"),
            _resolution("mention-object", "fever"),
        ),
    )

    assert [claim.context_clause for claim in result.accepted] == [
        "Observed in adults.",
        "Observed in a second experimental context.",
    ]
    assert len({claim.claim_id for claim in result.accepted}) == 2


@pytest.mark.unit
def test_judge_formula_golden_and_low_quality_is_not_a_hard_gate() -> None:
    claim = _assembled()
    fixture = _GOLDEN["judgeFormula"]
    scores = fixture["scores"]
    judge = validate_judge_output(
        claim,
        JudgeOutput(
            claim_id=claim.claim_id,
            grammar=scores["grammar"],
            attribution=scores["attribution"],
            evidence=scores["evidence"],
            context=scores["context"],
            reason="Grounded in the exact result sentence.",
            grounded_quote=_QUOTE,
        ),
        source_text=_QUOTE,
    )
    final = finalize_claim(claim, judge)

    assert judge.quality == pytest.approx(fixture["expected"])
    assert final.status is ClaimStatus.ACCEPTED
    assert final.eligible is True

    low = replace(judge, grammar=0.0, attribution=0.0, evidence=0.0, context=0.0, quality=0.0)
    assert finalize_claim(claim, low).eligible is True


@pytest.mark.unit
@pytest.mark.parametrize("score", [-0.01, 1.01])
def test_invalid_judge_output_fails_without_a_fake_default(score: float) -> None:
    claim = _assembled()
    with pytest.raises(ValueError, match=r"\[0, 1\]"):
        validate_judge_output(
            claim,
            JudgeOutput(
                claim_id=claim.claim_id,
                grammar=score,
                attribution=0.5,
                evidence=0.5,
                context=0.5,
                reason="Invalid score.",
                grounded_quote=_QUOTE,
            ),
            source_text=_QUOTE,
        )


@pytest.mark.unit
@pytest.mark.parametrize(
    ("assertion", "resolution"),
    [
        (_assertion(polarity="UNKNOWN"), None),
        (_assertion(assertion_kind="REVIEW_REQUIRED"), None),
        (
            _assertion(),
            replace(
                _resolution("mention-subject", "provisional"),
                status=ResolutionStatus.REVIEW_REQUIRED,
                selected_candidate_id="candidate",
            ),
        ),
    ],
)
def test_review_conditions_map_to_inactive_needs_review(
    assertion: ValidatedAssertion,
    resolution: ResolutionEvent | None,
) -> None:
    claim = _assembled(assertion=assertion, subject_resolution=resolution)
    judge = validate_judge_output(
        claim,
        JudgeOutput(claim.claim_id, 1.0, 1.0, 1.0, 1.0, "Valid.", _QUOTE),
        source_text=_QUOTE,
    )
    final = finalize_claim(claim, judge)

    assert final.status is ClaimStatus.NEEDS_REVIEW
    assert final.active is False
    assert final.eligible is False


@pytest.mark.unit
def test_independent_sources_produce_independent_claim_ids() -> None:
    relations = (_relation(),)
    assertions = (_assertion(),)
    resolutions = (
        _resolution("mention-subject", "aspirin"),
        _resolution("mention-object", "fever"),
    )
    first = assemble_claims(
        source_id="source-1",
        relations=relations,
        assertions=assertions,
        resolutions=resolutions,
    ).accepted[0]
    second = assemble_claims(
        source_id="source-2",
        relations=(_relation(),),
        assertions=(_assertion(),),
        resolutions=(
            _resolution("mention-subject", "aspirin"),
            _resolution("mention-object", "fever"),
        ),
    ).accepted[0]

    assert first.claim_id != second.claim_id
