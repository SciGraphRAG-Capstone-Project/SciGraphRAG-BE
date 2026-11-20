import pytest

from scigraphrag.pipeline.chunking.artifact import ScientificChunk
from scigraphrag.pipeline.extraction.assertions import (
    AssertionProposal,
    AssertionSchema,
    QualifierProposal,
    validate_assertions,
)
from scigraphrag.pipeline.extraction.mentions import MentionProposal, validate_mentions
from scigraphrag.pipeline.extraction.relations import RelationProposal, validate_relations


def _chunk() -> ScientificChunk:
    text = "Aspirin reduces fever by 20% in adults. Aspirin was measured separately."
    return ScientificChunk(
        chunk_id="chunk-1",
        text=text,
        start_offset=100,
        end_offset=100 + len(text),
        page_numbers=(1,),
        section_path=("Results",),
        source_element_ids=("element-1",),
        component_refs=(),
        citations=(),
        source_language="en",
        source_attribution="source_paper",
        chunker_version="structure-aware-v1",
        sha256="a" * 64,
    )


def test_stage_1_repairs_only_a_unique_surface_and_keeps_absolute_offsets() -> None:
    chunk = _chunk()
    result = validate_mentions(
        chunk,
        (
            MentionProposal("m1", "Aspirin", "DRUG", 0, 7),
            MentionProposal("m2", "fever", "CONDITION", 0, 1),
            MentionProposal("m3", "Aspirin", "DRUG", 2, 3),
        ),
    )

    assert len(result.accepted) == 2
    assert result.accepted[1].repaired_span is True
    assert result.accepted[1].start_offset == chunk.text.index("fever")
    assert result.accepted[1].absolute_start_offset == 100 + chunk.text.index("fever")
    assert [finding.code for finding in result.rejected] == ["surface_span_mismatch"]
    assert len({mention.mention_id for mention in result.accepted}) == 2


def test_stage_2_isolates_relation_failures_and_requires_unique_exact_evidence() -> None:
    chunk = _chunk()
    mentions = validate_mentions(
        chunk,
        (
            MentionProposal("m1", "Aspirin", "DRUG", 0, 7),
            MentionProposal("m2", "fever", "CONDITION", 16, 21),
        ),
    ).accepted

    def policy(proposal: RelationProposal, subject: object, object_: object) -> str | None:
        del subject, object_
        return None if proposal.predicate == "REDUCES" else "predicate is not in the ontology"

    result = validate_relations(
        chunk,
        mentions,
        (
            RelationProposal(
                "r1",
                "m1",
                "REDUCES",
                "m2",
                "reduces",
                "Aspirin reduces fever by 20% in adults.",
            ),
            RelationProposal("r2", "m1", "REDUCES", "m2", "reduces", "Aspirin"),
            RelationProposal("r3", "m1", "CAUSES", "m2", "causes", "fever"),
        ),
        relation_policy=policy,
    )

    assert len(result.accepted) == 1
    evidence = result.accepted[0].evidence
    assert chunk.text[evidence.start_offset : evidence.end_offset] == evidence.quote
    assert evidence.absolute_start_offset == chunk.start_offset + evidence.start_offset
    assert {finding.code for finding in result.rejected} == {
        "ambiguous_evidence_quote",
        "relation_policy_issue",
    }


def test_stage_3_requires_preserved_wording_grounded_quotes_and_configured_enums() -> None:
    chunk = _chunk()
    mentions = validate_mentions(
        chunk,
        (
            MentionProposal("m1", "Aspirin", "DRUG", 0, 7),
            MentionProposal("m2", "fever", "CONDITION", 16, 21),
        ),
    ).accepted
    relation = validate_relations(
        chunk,
        mentions,
        (
            RelationProposal(
                "r1",
                "m1",
                "REDUCES",
                "m2",
                "reduces",
                "Aspirin reduces fever by 20% in adults.",
            ),
        ),
    ).accepted
    schema = AssertionSchema(
        polarities=frozenset({"POSITIVE", "UNKNOWN"}),
        modalities=frozenset({"ASSERTED"}),
        assertion_kinds=frozenset({"FACTUAL", "REVIEW_REQUIRED"}),
    )

    result = validate_assertions(
        chunk,
        relation,
        (
            AssertionProposal(
                relation_id="r1",
                original_relation_phrase="reduces",
                context_index=0,
                context_clause="A reduction was observed in adults.",
                polarity="POSITIVE",
                modality="ASSERTED",
                assertion_kind="FACTUAL",
                qualifiers=(QualifierProposal("population", "adults", "in adults"),),
                supporting_quotes=("Aspirin reduces fever by 20% in adults.",),
            ),
            AssertionProposal(
                relation_id="r1",
                original_relation_phrase="changed wording",
                context_index=1,
                context_clause="Changed.",
                polarity="POSITIVE",
                modality="ASSERTED",
                assertion_kind="FACTUAL",
                qualifiers=(),
                supporting_quotes=("fever",),
            ),
            AssertionProposal(
                relation_id="r1",
                original_relation_phrase="reduces",
                context_index=2,
                context_clause="Invalid enum.",
                polarity="NEGATIVE",
                modality="ASSERTED",
                assertion_kind="FACTUAL",
                qualifiers=(),
                supporting_quotes=("fever",),
            ),
        ),
        schema=schema,
    )

    assert len(result.accepted) == 1
    assert result.accepted[0].qualifiers[0].value == "adults"
    assert {finding.code for finding in result.rejected} == {
        "relation_wording_mismatch",
        "invalid_assertion_enum",
    }


def test_stage_3_rejects_missing_or_ambiguous_support_without_promoting_to_review() -> None:
    chunk = _chunk()
    result = validate_assertions(
        chunk,
        (),
        (
            AssertionProposal(
                relation_id="missing",
                original_relation_phrase="unknown",
                context_index=0,
                context_clause="Unsupported.",
                polarity="UNKNOWN",
                modality="ASSERTED",
                assertion_kind="REVIEW_REQUIRED",
                qualifiers=(),
                supporting_quotes=("Aspirin",),
            ),
        ),
        schema=AssertionSchema(
            polarities=frozenset({"UNKNOWN"}),
            modalities=frozenset({"ASSERTED"}),
            assertion_kinds=frozenset({"REVIEW_REQUIRED"}),
        ),
    )

    assert result.accepted == ()
    assert result.rejected[0].code == "unknown_relation"


def test_stage_3_rejects_invalid_schema_support_and_qualifier_evidence() -> None:
    chunk = _chunk()
    mentions = validate_mentions(
        chunk,
        (
            MentionProposal("m1", "Aspirin", "DRUG", 0, 7),
            MentionProposal("m2", "fever", "CONDITION", 16, 21),
        ),
    ).accepted
    relation = validate_relations(
        chunk,
        mentions,
        (
            RelationProposal(
                "r1",
                "m1",
                "REDUCES",
                "m2",
                "reduces",
                "Aspirin reduces fever by 20% in adults.",
            ),
        ),
    ).accepted
    schema = AssertionSchema(
        polarities=frozenset({"POSITIVE"}),
        modalities=frozenset({"ASSERTED"}),
        assertion_kinds=frozenset({"FACTUAL"}),
    )
    base = dict(
        relation_id="r1",
        original_relation_phrase="reduces",
        context_clause="A reduction was observed.",
        polarity="POSITIVE",
        modality="ASSERTED",
        assertion_kind="FACTUAL",
    )

    with pytest.raises(ValueError, match="allowlists"):
        AssertionSchema(frozenset(), frozenset({"ASSERTED"}), frozenset({"FACTUAL"}))

    result = validate_assertions(
        chunk,
        relation,
        (
            AssertionProposal(
                **base,
                context_index=0,
                qualifiers=(),
                supporting_quotes=(),
            ),
            AssertionProposal(
                **base,
                context_index=1,
                qualifiers=(),
                supporting_quotes=("Aspirin",),
            ),
            AssertionProposal(
                **base,
                context_index=2,
                qualifiers=(QualifierProposal("population", "adults", "not in source"),),
                supporting_quotes=("fever",),
            ),
        ),
        schema=schema,
    )

    assert result.accepted == ()
    assert [finding.code for finding in result.rejected] == [
        "missing_support",
        "invalid_support_quote",
        "invalid_qualifier_evidence",
    ]
