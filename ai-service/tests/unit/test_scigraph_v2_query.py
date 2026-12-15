from typing import Any, cast
from uuid import NAMESPACE_URL, uuid5

import pytest
from tests.unit.test_graph_research import (
    BUILD_ID,
    PROJECT_ID,
    FakeEmbeddings,
    FakeRepository,
    _context,
    _qa,
    _service,
)

from scigraphrag.application.ports.outbound.graph_repository import (
    GraphPathCandidate,
    PlanRetrievalResult,
)
from scigraphrag.application.ports.outbound.model_provider import StructuredGenerationResult
from scigraphrag.pipeline.source.artifact import JsonObject


def _step(
    step_id: str, branch: str | None, root: str, target: str, kind: str = "entity"
) -> dict[str, Any]:
    return {
        "step_id": step_id,
        "branch": branch,
        "source_entity_mention": root,
        "relation_text": "connects",
        "target_variable": target,
        "depends_on": [],
        "answer_kind": kind,
        "constraints": [],
        "semantic_search_text": f"{root} connects {target}",
    }


def _plan(plan_type: str) -> JsonObject:
    base: JsonObject = {
        "plan_type": plan_type,
        "compare_op": None,
        "compare_attribute": None,
        "expected_entity_mention": None,
        "answer_variable": "?x",
        "steps": [_step("s1", None, "Aspirin", "?x")],
    }
    if plan_type == "VERIFY":
        base["expected_entity_mention"] = "fever"
    if plan_type == "PARALLEL_COMPARE":
        base.update(
            {
                "compare_op": "ARGMIN",
                "compare_attribute": "year",
                "answer_variable": None,
                "steps": [
                    _step("s1", "a", "Film A", "?ya", "value"),
                    _step("s2", "b", "Film B", "?yb", "value"),
                ],
            }
        )
    if plan_type == "CONVERGING":
        base["steps"] = [
            _step("s1", "a", "Film A", "?x"),
            _step("s2", "b", "Film B", "?x"),
        ]
    return base


class _Repository(FakeRepository):
    def __init__(self, endpoints: dict[str, tuple[str, str]]) -> None:
        super().__init__(())
        self.endpoints = endpoints
        self.recovery_calls = 0

    def pipeline_config_id(self, project_id: Any, build_id: Any) -> str:
        assert (project_id, build_id) == (PROJECT_ID, BUILD_ID)
        return "scigraph-v2-test"

    def match_scigraph_predicates(self, *args: Any) -> tuple[str, ...]:
        return ("connects",)

    def retrieve_linear_plan(
        self, project_id: Any, build_id: Any, plan: Any, *args: Any, **kwargs: Any
    ) -> PlanRetrievalResult:
        self.retrieval = (project_id, build_id, plan, args, kwargs)
        root = plan.root_mention
        target_id, target_name = self.endpoints[root]
        claim_id = str(uuid5(NAMESPACE_URL, "scigraph-test-claim:" + root))
        context = {**_context(), "claimId": claim_id}
        path = GraphPathCandidate(
            "root-" + root,
            root,
            target_id,
            target_name,
            (claim_id,),
            ("connects",),
            0.9,
        )
        return PlanRetrievalResult((context,), "root-" + root, 1, paths=(path,))

    def recover_scigraph_claims(self, *args: Any) -> tuple[JsonObject, ...]:
        self.recovery_calls += 1
        return ({**_context(), "claimId": str(uuid5(NAMESPACE_URL, "recovery-claim"))},)


class _Llm:
    def __init__(self, plan: JsonObject, *, repair: bool = False, unknown: bool = False) -> None:
        self.plan = plan
        self.repair = repair
        self.unknown = unknown
        self.calls = 0

    def generate_structured(self, request: Any) -> StructuredGenerationResult:
        self.calls += 1
        if self.repair and self.calls == 1:
            value: JsonObject = {"plan_type": "INVALID"}
        elif self.calls == 1 or (self.repair and self.calls == 2):
            value = self.plan
        elif self.unknown and self.calls == (3 if self.repair else 2):
            value = {"outcome": "INSUFFICIENT_EVIDENCE", "answer": "unknown"}
        else:
            value = {"outcome": "ANSWERED", "answer": "model prose"}
        return StructuredGenerationResult(value=value, raw_text="{}", response_model="qwen-test")


@pytest.mark.parametrize(
    ("plan_type", "question", "endpoints", "expected"),
    [
        ("LINEAR", "How does Aspirin work?", {"Aspirin": ("e-fever", "fever")}, "model prose"),
        ("VERIFY", "Does Aspirin connect to fever?", {"Aspirin": ("e-fever", "fever")}, "yes"),
        (
            "PARALLEL_COMPARE",
            "Which was earlier, Film A or Film B?",
            {"Film A": ("e-2009", "2009"), "Film B": ("e-2013", "2013")},
            "Film A",
        ),
        (
            "CONVERGING",
            "Who links Film A and Film B?",
            {"Film A": ("e-director", "Director X"), "Film B": ("e-director", "Director X")},
            "Director X",
        ),
    ],
)
def test_v2_executes_all_four_plan_types(
    plan_type: str, question: str, endpoints: dict[str, tuple[str, str]], expected: str
) -> None:
    repository = _Repository(endpoints)
    llm = _Llm(_plan(plan_type))
    request = _qa().model_copy(update={"question": question})

    result = _service(repository, FakeEmbeddings(), cast(Any, llm)).qa(request)

    assert result["outcome"] == "ANSWERED"
    assert result["answer"] == expected
    assert result["retrievalSummary"]["planType"] == plan_type
    assert result["citations"]
    assert llm.calls == 2


def test_v2_repairs_once_and_recovers_unknown_from_claims() -> None:
    repository = _Repository({"Aspirin": ("e-fever", "fever")})
    llm = _Llm(_plan("LINEAR"), repair=True, unknown=True)
    result = _service(repository, FakeEmbeddings(), cast(Any, llm)).qa(
        _qa().model_copy(update={"question": "How does Aspirin work?"})
    )

    assert result["outcome"] == "ANSWERED"
    assert result["retrievalSummary"]["q3Repaired"] is True
    assert result["retrievalSummary"]["q8bAttempted"] is True
    assert repository.recovery_calls == 1
    assert llm.calls == 4
