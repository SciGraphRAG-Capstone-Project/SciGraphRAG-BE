import pytest

from scigraphrag.pipeline.retrieval.planning import (
    Direction,
    QueryPlanError,
    compile_query_plan,
    query_plan_schema,
)


def _plan() -> dict[str, object]:
    return {
        "planType": "LINEAR",
        "rootMention": "aspirin",
        "targetVariable": "x2",
        "steps": [
            {
                "stepId": "s1",
                "dependsOn": None,
                "fromVariable": "x0",
                "toVariable": "x1",
                "semanticSearchText": "aspirin inhibits enzyme",
                "candidatePredicates": ["INHIBITS"],
                "direction": "OUTGOING",
                "constraints": {
                    "targetEntityTypes": ["ENZYME"],
                    "polarity": "POSITIVE",
                    "modality": None,
                    "contextTerms": [],
                },
            },
            {
                "stepId": "s2",
                "dependsOn": "s1",
                "fromVariable": "x1",
                "toVariable": "x2",
                "semanticSearchText": "enzyme affects fever",
                "candidatePredicates": ["AFFECTS"],
                "direction": "ANY",
                "constraints": {
                    "targetEntityTypes": [],
                    "polarity": None,
                    "modality": None,
                    "contextTerms": ["adults"],
                },
            },
        ],
    }


@pytest.mark.unit
def test_compiler_accepts_continuous_registered_linear_plan() -> None:
    compiled = compile_query_plan(
        _plan(), predicate_registry=frozenset({"INHIBITS", "AFFECTS"}), max_steps=3
    )

    assert compiled.root_variable == "x0"
    assert compiled.target_variable == "x2"
    assert [step.step_id for step in compiled.steps] == ["s1", "s2"]
    assert compiled.steps[1].direction is Direction.ANY


@pytest.mark.unit
def test_provider_schema_uses_open_direction_and_no_unregistered_filters() -> None:
    schema = query_plan_schema()["schema"]
    step = schema["properties"]["steps"]["items"]  # type: ignore[index]
    properties = step["properties"]  # type: ignore[index]
    constraints = properties["constraints"]["properties"]  # type: ignore[index]

    assert properties["direction"] == {"type": "string", "const": "ANY"}
    assert constraints["targetEntityTypes"]["maxItems"] == 0
    assert constraints["polarity"] == {"type": "null"}
    assert constraints["modality"] == {"type": "null"}
    assert constraints["contextTerms"]["maxItems"] == 0


@pytest.mark.unit
@pytest.mark.parametrize(
    ("mutation", "message"),
    [
        (lambda plan: plan.update(planType="CONVERGING"), "LINEAR"),
        (
            lambda plan: plan["steps"][1].update(dependsOn=None),  # type: ignore[index,union-attr]
            "dependencies",
        ),
        (
            lambda plan: plan["steps"][1].update(fromVariable="other"),  # type: ignore[index,union-attr]
            "bindings",
        ),
        (
            lambda plan: plan["steps"][0].update(candidatePredicates=["INVENTED"]),  # type: ignore[index,union-attr]
            "predicate",
        ),
    ],
)
def test_compiler_rejects_unsupported_or_semantically_broken_plan(
    mutation: object, message: str
) -> None:
    plan = _plan()
    mutation(plan)  # type: ignore[operator]

    with pytest.raises(QueryPlanError, match=message):
        compile_query_plan(plan, predicate_registry=frozenset({"INHIBITS", "AFFECTS"}), max_steps=3)


@pytest.mark.unit
def test_compiler_fails_closed_above_runtime_step_bound() -> None:
    with pytest.raises(QueryPlanError, match="configured traversal bound"):
        compile_query_plan(
            _plan(), predicate_registry=frozenset({"INHIBITS", "AFFECTS"}), max_steps=1
        )
