"""Strict proposal schema and deterministic compiler for research-v1 Q&A plans."""

from dataclasses import dataclass
from enum import StrEnum
from typing import Annotated, Any

from pydantic import BaseModel, ConfigDict, Field, StringConstraints

from scigraphrag.pipeline.source.artifact import JsonObject


class QueryPlanError(ValueError):
    """A model-proposed plan cannot be executed without changing its meaning."""


class Direction(StrEnum):
    OUTGOING = "OUTGOING"
    INCOMING = "INCOMING"
    ANY = "ANY"


class _StrictProposal(BaseModel):
    model_config = ConfigDict(extra="forbid", frozen=True)


NonBlank = Annotated[str, StringConstraints(strip_whitespace=True, min_length=1, max_length=500)]


class StepConstraints(_StrictProposal):
    targetEntityTypes: tuple[NonBlank, ...] = ()
    polarity: NonBlank | None = None
    modality: NonBlank | None = None
    contextTerms: tuple[NonBlank, ...] = ()


class ProposedStep(_StrictProposal):
    stepId: NonBlank
    dependsOn: NonBlank | None = None
    fromVariable: NonBlank
    toVariable: NonBlank
    semanticSearchText: NonBlank
    candidatePredicates: Annotated[tuple[NonBlank, ...], Field(min_length=1)]
    direction: Direction
    constraints: StepConstraints = StepConstraints()


class ProposedPlan(_StrictProposal):
    planType: str
    rootMention: NonBlank
    targetVariable: NonBlank
    steps: Annotated[tuple[ProposedStep, ...], Field(min_length=1)]


@dataclass(frozen=True, slots=True)
class CompiledStep:
    step_id: str
    from_variable: str
    to_variable: str
    semantic_search_text: str
    candidate_predicates: tuple[str, ...]
    direction: Direction
    target_entity_types: tuple[str, ...]
    polarity: str | None
    modality: str | None
    context_terms: tuple[str, ...]
    target_constraints: tuple[tuple[str, str], ...] = ()


@dataclass(frozen=True, slots=True)
class CompiledPlan:
    root_mention: str
    root_variable: str
    target_variable: str
    steps: tuple[CompiledStep, ...]


def compile_query_plan(
    value: JsonObject,
    *,
    predicate_registry: frozenset[str],
    max_steps: int,
) -> CompiledPlan:
    """Compile only a continuous LINEAR plan; never repair or reorder model output."""
    try:
        proposal = ProposedPlan.model_validate(value)
    except ValueError as error:
        raise QueryPlanError("query plan violates the strict proposal schema") from error
    if proposal.planType != "LINEAR":
        raise QueryPlanError("only the approved LINEAR executor is available")
    if len(proposal.steps) > max_steps:
        raise QueryPlanError("query plan exceeds the configured traversal bound")
    if not predicate_registry:
        raise QueryPlanError("the active build has no eligible predicate registry")

    seen_ids: set[str] = set()
    root_variable = proposal.steps[0].fromVariable
    expected_from = root_variable
    expected_dependency: str | None = None
    compiled: list[CompiledStep] = []
    for position, step in enumerate(proposal.steps):
        if step.stepId in seen_ids:
            raise QueryPlanError("query plan step IDs must be unique")
        if step.dependsOn != expected_dependency:
            raise QueryPlanError("query plan dependencies must form one ordered chain")
        if step.fromVariable != expected_from or step.toVariable == step.fromVariable:
            raise QueryPlanError("query plan variable bindings are not continuous")
        predicates = tuple(dict.fromkeys(step.candidatePredicates))
        if any(predicate not in predicate_registry for predicate in predicates):
            raise QueryPlanError("query plan references a predicate outside the active build")
        compiled.append(
            CompiledStep(
                step_id=step.stepId,
                from_variable=step.fromVariable,
                to_variable=step.toVariable,
                semantic_search_text=step.semanticSearchText,
                candidate_predicates=predicates,
                direction=step.direction,
                target_entity_types=tuple(dict.fromkeys(step.constraints.targetEntityTypes)),
                polarity=step.constraints.polarity,
                modality=step.constraints.modality,
                context_terms=tuple(dict.fromkeys(step.constraints.contextTerms)),
            )
        )
        seen_ids.add(step.stepId)
        expected_dependency = step.stepId
        expected_from = step.toVariable
        if position == len(proposal.steps) - 1 and step.toVariable != proposal.targetVariable:
            raise QueryPlanError("targetVariable must be bound by the final step")
    return CompiledPlan(
        root_mention=proposal.rootMention,
        root_variable=root_variable,
        target_variable=proposal.targetVariable,
        steps=tuple(compiled),
    )


def query_plan_schema() -> JsonObject:
    """Provider-neutral JSON schema for the untrusted model proposal."""
    constraints: dict[str, Any] = {
        "type": "object",
        "properties": {
            "targetEntityTypes": {
                "type": "array",
                "items": {"type": "string"},
                "maxItems": 0,
            },
            "polarity": {"type": "null"},
            "modality": {"type": "null"},
            "contextTerms": {
                "type": "array",
                "items": {"type": "string"},
                "maxItems": 0,
            },
        },
        "required": ["targetEntityTypes", "polarity", "modality", "contextTerms"],
        "additionalProperties": False,
    }
    return {
        "name": "research_v1_linear_query_plan",
        "strict": True,
        "schema": {
            "type": "object",
            "properties": {
                "planType": {"type": "string", "const": "LINEAR"},
                "rootMention": {"type": "string"},
                "targetVariable": {"type": "string"},
                "steps": {
                    "type": "array",
                    "minItems": 1,
                    "items": {
                        "type": "object",
                        "properties": {
                            "stepId": {"type": "string"},
                            "dependsOn": {"type": ["string", "null"]},
                            "fromVariable": {"type": "string"},
                            "toVariable": {"type": "string"},
                            "semanticSearchText": {"type": "string"},
                            "candidatePredicates": {
                                "type": "array",
                                "minItems": 1,
                                "items": {"type": "string"},
                            },
                            "direction": {
                                "type": "string",
                                "const": "ANY",
                            },
                            "constraints": constraints,
                        },
                        "required": [
                            "stepId",
                            "dependsOn",
                            "fromVariable",
                            "toVariable",
                            "semanticSearchText",
                            "candidatePredicates",
                            "direction",
                            "constraints",
                        ],
                        "additionalProperties": False,
                    },
                },
            },
            "required": ["planType", "rootMention", "targetVariable", "steps"],
            "additionalProperties": False,
        },
    }
