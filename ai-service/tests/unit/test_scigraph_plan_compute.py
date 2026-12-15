from copy import deepcopy

import pytest
from tests.unit.test_scigraph_v2_query import _plan

from scigraphrag.application.ports.outbound.graph_repository import GraphPathCandidate
from scigraphrag.pipeline.retrieval.scigraph_compute import compute_scigraph_answer
from scigraphrag.pipeline.retrieval.scigraph_plan import (
    SciGraphPlanError,
    compile_scigraph_plan,
)


def _path(
    root: str, target: str, *, key: str = "connects", score: float = 0.9
) -> GraphPathCandidate:
    return GraphPathCandidate(
        "root-" + root,
        root,
        "target-" + target,
        target,
        ("claim-" + root + target + key,),
        (key,),
        score,
    )


def test_verify_distinguishes_support_negation_and_conflict() -> None:
    plan, _ = compile_scigraph_plan(
        _plan("VERIFY"), question="Does Aspirin connect to fever?", max_steps=4
    )
    support = _path("Aspirin", "fever")
    negation = _path("Aspirin", "fever", key="not connect")

    assert compute_scigraph_answer(plan, {None: (support,)}).status == "SUPPORTED"
    assert compute_scigraph_answer(plan, {None: (negation,)}).status == "NEGATED"
    conflict = compute_scigraph_answer(plan, {None: (support, negation)})
    assert conflict.status == "CONFLICT"
    assert conflict.answer is None


def test_compare_abstains_on_unparseable_or_equal_values() -> None:
    plan, _ = compile_scigraph_plan(
        _plan("PARALLEL_COMPARE"),
        question="Which was earlier, Film A or Film B?",
        max_steps=4,
    )
    branches = {"a": (_path("Film A", "unknown"),), "b": (_path("Film B", "2013"),)}
    assert compute_scigraph_answer(plan, branches).status == "NO_COMPARABLE_VALUE"
    branches["a"] = (_path("Film A", "2013"),)
    assert compute_scigraph_answer(plan, branches).status == "NO_COMPARABLE_VALUE"


def test_age_compare_autofix_and_convergence_without_intersection() -> None:
    raw = deepcopy(_plan("PARALLEL_COMPARE"))
    raw["compare_op"] = "ARGMAX"
    plan, fixes = compile_scigraph_plan(
        raw,
        question="Which Film A or Film B director was born earlier and is older?",
        max_steps=4,
    )
    assert plan.compare_op == "ARGMIN"
    assert fixes == ("P16",)

    converging, _ = compile_scigraph_plan(
        _plan("CONVERGING"), question="Who links Film A and Film B?", max_steps=4
    )
    result = compute_scigraph_answer(
        converging,
        {"a": (_path("Film A", "Director A"),), "b": (_path("Film B", "Director B"),)},
    )
    assert result.status == "NO_INTERSECTION"
    assert result.paths == ()


def test_q3_rejects_missing_branch_and_self_verification() -> None:
    plan = deepcopy(_plan("CONVERGING"))
    plan["steps"] = plan["steps"][:1]
    with pytest.raises(SciGraphPlanError):
        compile_scigraph_plan(plan, question="Who links Film A and Film B?", max_steps=4)
    verify = deepcopy(_plan("VERIFY"))
    verify["expected_entity_mention"] = "Aspirin"
    with pytest.raises(SciGraphPlanError):
        compile_scigraph_plan(verify, question="Does Aspirin connect?", max_steps=4)
