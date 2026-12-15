"""Online data model (spec 00 section 5).

Records written to results/traces are frozen pydantic models; the Q6 in-memory structures (Hop,
Path, ScoredPath) are slotted dataclasses, as the spec allows.
"""

from __future__ import annotations

from dataclasses import dataclass, replace
from typing import Any, Literal

from pydantic import BaseModel, ConfigDict, Field

from scigraph.ids import h


class OnlineRecord(BaseModel):
    model_config = ConfigDict(extra="forbid", frozen=True)


class Constraint(OnlineRecord):
    type: Literal["year", "date", "place", "number"]
    value: str


class Step(OnlineRecord):
    step_id: str
    branch: Literal["a", "b"] | None = None
    source_entity_mention: str
    relation_text: str
    target_variable: str
    depends_on: list[str]
    answer_kind: Literal["entity", "value"]
    constraints: list[Constraint] = Field(default_factory=list)
    semantic_search_text: str


class Plan(OnlineRecord):
    plan_type: Literal["LINEAR", "PARALLEL_COMPARE", "VERIFY", "CONVERGING"]
    compare_op: Literal["ARGMIN", "ARGMAX", "EQUALS"] | None = None
    compare_attribute: str | None = None
    expected_entity_mention: str | None = None
    answer_variable: str | None = None
    steps: list[Step]

    @property
    def two_branch(self) -> bool:
        return self.plan_type in ("PARALLEL_COMPARE", "CONVERGING")

    def chains(self) -> dict[str | None, list[Step]]:
        """Steps per branch in order of appearance: {None: steps} or {"a": .., "b": ..}."""
        if not self.two_branch:
            return {None: list(self.steps)}
        return {b: [s for s in self.steps if s.branch == b] for b in ("a", "b")}


class AutoFix(OnlineRecord):
    """One K6 edit of Q3 (spec 03 Q3.4): depends_on (P06a), search text (P14), answer_variable
    (P15), compare_op of an age comparison (P16, step_id None), with the value before and after."""

    code: Literal["P06a", "P14", "P15", "P16"]
    step_id: str | None
    before: Any
    after: Any


class PlanAudit(OnlineRecord):
    errors_first: list[str]
    repaired: bool
    errors_after_repair: list[str]
    dropped_constraints: list[str]
    status: Literal["OK", "PLAN_INVALID"]
    auto_fixes: list[AutoFix] = Field(default_factory=list)  # K6 edits of the accepted plan
    # Q3.7 counters this question raises (questions, fixed, already_ok, both_words, no_birth_step)
    age_compare: list[str] = Field(default_factory=list)
    multi_entity_suspect: bool = False  # first output: >= 3 branch values or >= 3 root steps
    reason: str | None = None  # "LLM_ERROR" when Q2/Q3 could not reach the model

    @property
    def failure_code(self) -> str | None:
        if self.status == "OK":
            return None
        return self.reason or "PLAN_INVALID"


class LinkCandidate(OnlineRecord):
    entity_id: str
    cos: float | None = None
    jw: float | None = None
    alias_hit: bool = False
    score: float | None = None


class ClaimHit(OnlineRecord):
    claim_id: str
    cos: float


class TripleSeed(OnlineRecord):
    """One candidate seed of sg_triple (spec 04b): an endpoint of the root step's top claims."""

    entity_id: str
    seed_score: float
    match: Literal["exact", "scored"]
    link_score: float
    claims: list[ClaimHit]


class SeedLink(OnlineRecord):
    mention: str
    role: Literal["root", "expected"]
    branch: Literal["a", "b"] | None = None
    method: Literal["value", "name_exact", "scored", "triple", "abstain", "none"]
    candidates: list[LinkCandidate] = Field(default_factory=list)
    selected: str | None = None
    selected_all: list[str] = Field(default_factory=list)  # sg_node: [selected]; sg_triple: <= 2
    triple_seeds: list[TripleSeed] = Field(default_factory=list)  # empty for sg_node
    fallback: bool = False  # sg_triple: the seed comes from the by-node procedure
    synonym_added: list[str] = Field(default_factory=list)
    abstain_reason: str | None = None

    @property
    def ok(self) -> bool:
        return self.method not in ("none", "abstain") and bool(self.selected_all)


# --- Q6 structures -------------------------------------------------------------------------------
@dataclass(frozen=True, slots=True)
class Hop:
    kind: Literal["claim", "synonym"]
    from_entity: str
    to_entity: str
    direction: Literal["out", "in", "syn"]
    claim_id: str | None = None
    synonym_id: str | None = None
    step_id: str | None = None
    rel_sim: float | None = None
    negated: bool | None = None  # claim hops: predicate_key holds not / never / no
    chunk_id: str | None = None  # claim hops: chunk of the claim's primary evidence

    @property
    def edge_id(self) -> str:
        return self.claim_id or self.synonym_id or ""

    def as_dict(self) -> dict[str, Any]:
        return {
            "kind": self.kind,
            "claim_id": self.claim_id,
            "synonym_id": self.synonym_id,
            "from_entity": self.from_entity,
            "to_entity": self.to_entity,
            "direction": self.direction,
            "step_id": self.step_id,
            "rel_sim": self.rel_sim,
            "negated": self.negated,
            "chunk_id": self.chunk_id,
        }


def path_id(branch: str | None, seed_entity: str, hops: tuple[Hop, ...] | list[Hop]) -> str:
    return "PTH_" + h(branch or "-", seed_entity, *[hop.edge_id for hop in hops])


@dataclass(frozen=True, slots=True)
class Path:
    path_id: str
    branch: str | None
    seed_entity: str
    hops: tuple[Hop, ...]
    bindings: tuple[tuple[str, str], ...]  # (variable, entity_id) in assignment order
    resource: float
    synonym_used: bool
    partial: bool = False  # spec 06b B: the chain died after this path's last step (Q6)

    @staticmethod
    def start(branch: str | None, seed: str, resource: float, hops: tuple[Hop, ...] = ()) -> Path:
        return Path(
            path_id=path_id(branch, seed, hops),
            branch=branch,
            seed_entity=seed,
            hops=hops,
            bindings=(),
            resource=resource,
            synonym_used=any(hop.kind == "synonym" for hop in hops),
        )

    @property
    def node(self) -> str:
        return self.hops[-1].to_entity if self.hops else self.seed_entity

    @property
    def nodes(self) -> list[str]:
        return [self.seed_entity, *[hop.to_entity for hop in self.hops]]

    @property
    def claim_hops(self) -> list[Hop]:
        return [hop for hop in self.hops if hop.kind == "claim"]

    @property
    def claim_ids(self) -> list[str]:
        return [hop.claim_id for hop in self.hops if hop.claim_id]

    @property
    def binding_map(self) -> dict[str, str]:
        return dict(self.bindings)

    @property
    def completed_steps(self) -> int:
        """Claim steps walked (spec 06b 3.1): the number of claim hops; for a complete path this
        is the number of steps of its chain."""
        return len(self.claim_hops)

    def as_partial(self) -> Path:
        return replace(self, partial=True)

    def extended(self, hops: list[Hop], variable: str | None, target: str, resource: float) -> Path:
        new_hops = self.hops + tuple(hops)
        bindings = self.bindings
        if variable is not None:
            bindings = tuple((v, e) for v, e in bindings if v != variable) + ((variable, target),)
        return Path(
            path_id=path_id(self.branch, self.seed_entity, new_hops),
            branch=self.branch,
            seed_entity=self.seed_entity,
            hops=new_hops,
            bindings=bindings,
            resource=resource,
            synonym_used=self.synonym_used or any(h_.kind == "synonym" for h_ in hops),
        )

    def with_resource(self, resource: float) -> Path:
        return replace(self, resource=resource)

    def as_dict(self) -> dict[str, Any]:
        return {
            "path_id": self.path_id,
            "branch": self.branch,
            "seed_entity": self.seed_entity,
            "hops": [hop.as_dict() for hop in self.hops],
            "bindings": dict(self.bindings),
            "resource": self.resource,
            "synonym_used": self.synonym_used,
            "partial": self.partial,
            "completed_steps": self.completed_steps,
        }


@dataclass(slots=True)
class ScoredPath:
    path: Path
    flow_raw: float
    flow: float
    semantic: float
    chunk_sim: float
    final: float
    rank: int = 0

    @property
    def path_id(self) -> str:
        return self.path.path_id

    def summary(self) -> dict[str, Any]:
        return {
            "path_id": self.path.path_id,
            "claim_ids": self.path.claim_ids,
            "final": self.final,
            "flow": self.flow,
            "semantic": self.semantic,
            "partial": self.path.partial,
            "completed_steps": self.path.completed_steps,
        }

    def as_dict(self) -> dict[str, Any]:
        return {
            **self.path.as_dict(),
            "flow_raw": self.flow_raw,
            "flow": self.flow,
            "semantic": self.semantic,
            "chunk_sim": self.chunk_sim,
            "final": self.final,
            "rank": self.rank,
        }


# --- Q7 results ----------------------------------------------------------------------------------
class CompareValue(OnlineRecord):
    entity_id: str
    normalized: str | None
    kind: str  # date | month | year | number | entity | unparsed


class CompareResult(OnlineRecord):
    result_type: Literal["compare"] = "compare"
    attribute: str | None
    op: str | None
    values: dict[str, CompareValue]
    winner_branch: Literal["a", "b"] | None = None
    winner_entity: str | None = None
    equal: bool | None = None  # EQUALS answer
    status: Literal["OK", "NO_COMPARABLE_VALUE"]


class VerifyResult(OnlineRecord):
    result_type: Literal["verify"] = "verify"
    expected_entity: str | None
    expected_mention: str | None = None
    matched_path_ids: list[str]
    classes: dict[str, str] = Field(default_factory=dict)  # path_id -> N | G
    status: Literal["SUPPORTED", "NEGATED", "CONFLICT", "NOT_FOUND"]


class IntersectionNode(OnlineRecord):
    entity_id: str
    score: float
    path_id_a: str
    path_id_b: str


class IntersectionResult(OnlineRecord):
    result_type: Literal["intersection"] = "intersection"
    nodes: list[IntersectionNode]
    status: Literal["OK", "NO_INTERSECTION"]


Computed = CompareResult | VerifyResult | IntersectionResult


class PassageSelection(OnlineRecord):
    """Q8.2 of spec 06b: the passages printed in the answer prompt, in label order."""

    selected: list[dict[str, Any]]  # {label: "P1", source_id, chunk_ids, kind, chars}
    texts: list[str]  # passage_text of each selected row (not written to traces)
    skipped: list[dict[str, Any]]  # {source_id, chunk_ids, reason: "MAX_CHUNKS" | "BUDGET"}
    chars_total: int
    covered: list[str]  # chunks of the hops / seeds covered by a printed passage, label order
    seed_labels: dict[str, list[str]] = Field(default_factory=dict)  # seed entity -> labels

    @property
    def label_of(self) -> dict[str, str]:
        """Every chunk of a printed passage -> its label (the first passage wins)."""
        labels: dict[str, str] = {}
        for row in self.selected:
            for chunk_id in row["chunk_ids"]:
                labels.setdefault(chunk_id, row["label"])
        return labels

    @property
    def chunk_ids(self) -> list[str]:
        return list(self.covered)


class QuestionResult(OnlineRecord):
    question_id: str
    kg_scope_id: str | None
    config_hash: str
    variant: Literal["sg_node", "sg_triple", "pathrag"]
    plan_type: str | None
    failure_code: str | None
    qwen_answer: str
    graph_answer: str | None  # error analysis only, never scored as a configuration
    top_paths: list[dict[str, Any]]
    chunk_ids: list[str]  # chunks of hops / seeds covered by the printed passages, label order
    computed: dict[str, Any] | None
    # spec 06b 6.1: passages = [{label, source_id, chunk_ids, kind, chars}]. The defaults only let
    # rows of original PathRAG validate (it has no passages); the pipeline always sets both.
    passages: list[dict[str, Any]] = Field(default_factory=list)
    context_kind: Literal["full", "partial", "seed", "none"] | None = None
    # spec 10 (M31) Q8b: false / None when Q8b is off or did not run; qwen_answer = final answer
    q8b_used: bool = False
    q8_answer_first: str | None = None  # the Q8 answer before Q8b
    q8b_answer: str | None = None  # the Q8b answer after Q8.7 post-processing
    q8b_error: Literal["LLM_ERROR"] | None = None


class CostRecord(OnlineRecord):
    question_id: str
    llm_calls: int
    prompt_tokens: int
    output_tokens: int
    chunk_chars: int = 0
    seconds: dict[str, float]
