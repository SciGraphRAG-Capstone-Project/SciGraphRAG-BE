"""Regression coverage for multiline text extracted from PDFs."""

from types import SimpleNamespace
from typing import Any, cast

from scigraph.embed.representations import fact_text, profile_text


def test_profile_fact_stays_on_one_line_when_graph_terms_contain_newlines() -> None:
    entities = {
        "subject": SimpleNamespace(canonical_name="Oyvind\nTafjord"),
        "object": SimpleNamespace(canonical_name="ARC\nDA"),
    }
    claim = SimpleNamespace(
        subject_entity_id="subject",
        object_entity_id="object",
        predicate="author of\nThink you have solved direct-answer question answering?",
    )
    entity = SimpleNamespace(canonical_name="Oyvind Tafjord", aliases=())

    fact = fact_text(cast(Any, claim), cast(Any, entities))
    profile = profile_text(cast(Any, entity), [cast(Any, claim)], cast(Any, entities))

    assert fact == (
        "Oyvind Tafjord author of Think you have solved direct-answer question answering? ARC DA"
    )
    assert profile.split("facts:\n", 1)[1].splitlines() == [f"- {fact}"]
