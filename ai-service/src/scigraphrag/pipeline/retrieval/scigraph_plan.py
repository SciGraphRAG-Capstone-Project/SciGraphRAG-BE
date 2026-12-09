"""Versioned SciGraph Q2/Q3 plan contract and deterministic branch checks."""

from __future__ import annotations

import re
from dataclasses import dataclass
from typing import Any, Literal

from pydantic import BaseModel, ConfigDict, Field, ValidationError

from scigraphrag.pipeline.source.artifact import JsonObject


class SciGraphPlanError(ValueError):
    """The proposed graph plan cannot be safely executed."""


class _Strict(BaseModel):
    model_config = ConfigDict(extra="forbid", frozen=True)


class SciGraphConstraint(_Strict):
    type: Literal["year", "date", "place", "number"]
    value: str


class SciGraphStep(_Strict):
    step_id: str
    branch: Literal["a", "b"] | None
    source_entity_mention: str
    relation_text: str
    target_variable: str
    depends_on: tuple[str, ...]
    answer_kind: Literal["entity", "value"]
    constraints: tuple[SciGraphConstraint, ...]
    semantic_search_text: str


class SciGraphPlan(_Strict):
    plan_type: Literal["LINEAR", "VERIFY", "PARALLEL_COMPARE", "CONVERGING"]
    compare_op: Literal["ARGMIN", "ARGMAX", "EQUALS"] | None
    compare_attribute: str | None
    expected_entity_mention: str | None
    answer_variable: str | None
    steps: tuple[SciGraphStep, ...] = Field(min_length=1, max_length=4)

    def chains(self) -> dict[str | None, tuple[SciGraphStep, ...]]:
        if self.plan_type in {"LINEAR", "VERIFY"}:
            return {None: self.steps}
        return {
            branch: tuple(step for step in self.steps if step.branch == branch)
            for branch in ("a", "b")
        }


@dataclass(frozen=True, slots=True)
class PlanAudit:
    repaired: bool
    auto_fixes: tuple[str, ...]


def _name_key(value: str) -> str:
    return " ".join(re.findall(r"\w+", value.casefold()))


def compile_scigraph_plan(
    value: JsonObject, *, question: str, max_steps: int
) -> tuple[SciGraphPlan, tuple[str, ...]]:
    try:
        plan = SciGraphPlan.model_validate(value)
    except ValidationError as error:
        raise SciGraphPlanError("Q2 plan violates the SciGraph schema") from error
    ids = [step.step_id for step in plan.steps]
    if len(set(ids)) != len(ids) or any(not re.fullmatch(r"s[1-9]", item) for item in ids):
        raise SciGraphPlanError("Q3 step IDs must be unique s1..s9")
    fixes: list[str] = []
    chains = plan.chains()
    two_branch = plan.plan_type in {"PARALLEL_COMPARE", "CONVERGING"}
    if two_branch and set(chains) != {"a", "b"}:
        raise SciGraphPlanError("Q3 requires exactly branches a and b")
    for branch, chain in chains.items():
        if not chain or len(chain) > min(
            max_steps, 2 if two_branch else 3 if plan.plan_type == "VERIFY" else 4
        ):
            raise SciGraphPlanError("Q3 branch exceeds its step bound")
        if any(step.branch != branch for step in chain):
            raise SciGraphPlanError("Q3 step branch differs from its chain")
        previous: SciGraphStep | None = None
        for step in chain:
            if not step.source_entity_mention.strip() or not step.relation_text.strip():
                raise SciGraphPlanError("Q3 root/relation text must be nonblank")
            if not re.fullmatch(r"\?[a-z][a-z0-9_]*", step.target_variable):
                raise SciGraphPlanError("Q3 target variable is invalid")
            if previous is None:
                if step.depends_on or step.source_entity_mention.startswith("?"):
                    raise SciGraphPlanError("Q3 root step must name an entity")
                if _name_key(step.source_entity_mention) not in _name_key(question):
                    raise SciGraphPlanError("Q3 root entity is absent from the question")
            elif (
                step.depends_on != (previous.step_id,)
                or step.source_entity_mention != previous.target_variable
            ):
                raise SciGraphPlanError("Q3 branch dependencies are not continuous")
            previous = step
    if plan.plan_type == "VERIFY":
        expected = plan.expected_entity_mention
        if (
            not expected
            or _name_key(expected) not in _name_key(question)
            or _name_key(expected) == _name_key(plan.steps[0].source_entity_mention)
            or plan.steps[-1].answer_kind != "entity"
        ):
            raise SciGraphPlanError("Q3 VERIFY requires a named expected entity")
    elif plan.expected_entity_mention is not None:
        raise SciGraphPlanError("Q3 expected entity applies only to VERIFY")
    if plan.plan_type == "PARALLEL_COMPARE":
        if plan.compare_op is None or not plan.compare_attribute:
            raise SciGraphPlanError("Q3 comparison requires operation and attribute")
        if plan.compare_op != "EQUALS" and any(
            chain[-1].answer_kind != "value" for chain in chains.values()
        ):
            raise SciGraphPlanError("Q3 ARGMIN/ARGMAX branches must end in values")
        words = _name_key(question)
        if "born" in words or "birth" in words:
            if re.search(r"\b(older|oldest|elder|eldest)\b", words):
                wanted = "ARGMIN"
            elif re.search(r"\b(younger|youngest)\b", words):
                wanted = "ARGMAX"
            else:
                wanted = plan.compare_op
            if wanted != plan.compare_op:
                plan = plan.model_copy(update={"compare_op": wanted})
                fixes.append("P16")
    elif plan.compare_op is not None:
        raise SciGraphPlanError("Q3 comparison operation applies only to PARALLEL_COMPARE")
    if plan.plan_type == "CONVERGING":
        last_a, last_b = chains["a"][-1], chains["b"][-1]
        if (
            _name_key(chains["a"][0].source_entity_mention)
            == _name_key(chains["b"][0].source_entity_mention)
            or last_a.target_variable != last_b.target_variable
            or last_a.answer_kind != "entity"
            or last_b.answer_kind != "entity"
            or plan.answer_variable != last_a.target_variable
        ):
            raise SciGraphPlanError("Q3 CONVERGING branches must bind one entity variable")
    if plan.plan_type in {"LINEAR", "VERIFY"}:
        target = plan.steps[-1].target_variable
        if plan.answer_variable != target:
            plan = plan.model_copy(update={"answer_variable": target})
            fixes.append("P15")
    filtered_steps: list[SciGraphStep] = []
    for step in plan.steps:
        constraints = tuple(
            item for item in step.constraints if _name_key(item.value) in _name_key(question)
        )
        if len(constraints) != len(step.constraints):
            fixes.append("P13")
        filtered_steps.append(step.model_copy(update={"constraints": constraints}))
    plan = plan.model_copy(update={"steps": tuple(filtered_steps)})
    return plan, tuple(fixes)


def scigraph_plan_schema() -> JsonObject:
    """Strict provider schema for the four research plan types."""
    step: dict[str, Any] = {
        "type": "object",
        "properties": {
            "step_id": {"type": "string"},
            "branch": {"type": ["string", "null"], "enum": ["a", "b", None]},
            "source_entity_mention": {"type": "string"},
            "relation_text": {"type": "string"},
            "target_variable": {"type": "string"},
            "depends_on": {"type": "array", "items": {"type": "string"}},
            "answer_kind": {"type": "string", "enum": ["entity", "value"]},
            "constraints": {
                "type": "array",
                "items": {
                    "type": "object",
                    "properties": {
                        "type": {"type": "string", "enum": ["year", "date", "place", "number"]},
                        "value": {"type": "string"},
                    },
                    "required": ["type", "value"],
                    "additionalProperties": False,
                },
            },
            "semantic_search_text": {"type": "string"},
        },
        "required": [
            "step_id",
            "branch",
            "source_entity_mention",
            "relation_text",
            "target_variable",
            "depends_on",
            "answer_kind",
            "constraints",
            "semantic_search_text",
        ],
        "additionalProperties": False,
    }
    properties: dict[str, Any] = {
        "plan_type": {
            "type": "string",
            "enum": ["LINEAR", "VERIFY", "PARALLEL_COMPARE", "CONVERGING"],
        },
        "compare_op": {"type": ["string", "null"], "enum": ["ARGMIN", "ARGMAX", "EQUALS", None]},
        "compare_attribute": {"type": ["string", "null"]},
        "expected_entity_mention": {"type": ["string", "null"]},
        "answer_variable": {"type": ["string", "null"]},
        "steps": {"type": "array", "minItems": 1, "maxItems": 4, "items": step},
    }
    return {
        "name": "scigraph_q2_plan_v2",
        "strict": True,
        "schema": {
            "type": "object",
            "properties": properties,
            "required": list(properties),
            "additionalProperties": False,
        },
    }
