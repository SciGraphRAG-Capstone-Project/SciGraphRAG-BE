"""Q7: path scores and code-computed results (spec 05 Q7). No LLM call.

Q7.1 ranks paths within one chain or one branch:
Final = w_flow * Flow + w_semantic * Semantic + w_chunk * ChunkSim, also for the partial paths of a
dead chain (spec 06b 3.2: a branch holds only complete or only partial paths). Q7.2-Q7.5 run only
when every branch has complete paths; their result feeds the "Computed ..." lines of Q8 and
``graph_answer`` (error analysis only).
"""

from __future__ import annotations

import re
from collections.abc import Callable
from dataclasses import dataclass, field
from typing import Any

from scigraph.online.config import OnlineConfig
from scigraph.online.kg_memory import KGMemory
from scigraph.online.models import (
    CompareResult,
    CompareValue,
    Computed,
    IntersectionNode,
    IntersectionResult,
    Path,
    Plan,
    ScoredPath,
    VerifyResult,
)
from scigraph.text.normalize import name_key


# --- Q7.1 -----------------------------------------------------------------------------------------
def path_components(path: Path, chunk_cos: Callable[[str], float]) -> tuple[float, float]:
    """(Semantic, ChunkSim): means over the claim hops of (rel_sim + 1) / 2 and of
    (cos(q_question, chunk of the hop) + 1) / 2; a chunk used by two hops counts twice."""
    hops = path.claim_hops
    rels = [hop.rel_sim for hop in hops if hop.rel_sim is not None]
    semantic = sum((r + 1) / 2 for r in rels) / len(rels) if rels else 0.0
    sims = [(chunk_cos(hop.chunk_id) + 1) / 2 for hop in hops if hop.chunk_id is not None]
    chunk_sim = sum(sims) / len(sims) if sims else 0.0
    return semantic, chunk_sim


def score_paths(
    paths: list[Path], config: OnlineConfig, chunk_cos: Callable[[str], float]
) -> list[ScoredPath]:
    if not paths:
        return []
    s = config.scoring
    resources = [p.resource for p in paths]
    low, high = min(resources), max(resources)
    scored = []
    for p in paths:
        flow = 0.5 if high == low else (p.resource - low) / (high - low)
        semantic, chunk_sim = path_components(p, chunk_cos)
        final = s.w_flow * flow + s.w_semantic * semantic + s.w_chunk * chunk_sim
        scored.append(ScoredPath(p, p.resource, flow, semantic, chunk_sim, final))
    return assign_ranks(scored)


def assign_ranks(scored: list[ScoredPath]) -> list[ScoredPath]:
    scored.sort(key=lambda s: (-s.final, s.path.path_id))
    for i, s in enumerate(scored, 1):
        s.rank = i
    return scored


def chunk_cosine(vectors: Any, q_question: Any) -> Callable[[str], float]:
    """cos(q_question, chunk vector), memoized per question."""
    memo: dict[str, float] = {}

    def cos(chunk_id: str) -> float:
        if chunk_id not in memo:
            memo[chunk_id] = float(vectors.cos("chunk_text", q_question, [chunk_id])[0])
        return memo[chunk_id]

    return cos


def score_branches(
    paths: dict[str | None, list[Path]], config: OnlineConfig, chunk_cos: Callable[[str], float]
) -> dict[str | None, list[ScoredPath]]:
    return {b: score_paths(p, config, chunk_cos) for b, p in paths.items()}


# --- value parsing (Q7.3) -------------------------------------------------------------------------
_DATE = re.compile(r"^(\d{4})-(\d{2})-(\d{2})$")
_MONTH = re.compile(r"^(\d{4})-(\d{2})$")
_YEAR = re.compile(r"^\d{4}$")
_NUMBER = re.compile(r"^-?\d+(?:\.\d+)?$")


def parse_value(normalized: str | None) -> tuple[str, Any] | None:
    if not normalized:
        return None
    if m := _DATE.match(normalized):
        return "date", tuple(int(x) for x in m.groups())
    if m := _MONTH.match(normalized):
        return "month", tuple(int(x) for x in m.groups())
    if _YEAR.match(normalized):
        return "year", (int(normalized),)
    if _NUMBER.match(normalized):
        return "number", float(normalized)
    return None


def comparable(a: tuple[str, Any], b: tuple[str, Any]) -> tuple[Any, Any] | None:
    """Keys compared at the coarser granularity; None when a number meets a date."""
    if (a[0] == "number") != (b[0] == "number"):
        return None
    if a[0] == "number":
        return a[1], b[1]
    depth = min(len(a[1]), len(b[1]))
    return a[1][:depth], b[1][:depth]


# --- Q7.2-Q7.5 ------------------------------------------------------------------------------------
@dataclass
class ComputeOutcome:
    computed: Computed | None
    graph_answer: str | None
    codes: list[str] = field(default_factory=list)
    trace: dict[str, Any] = field(default_factory=dict)


def path_classes(path: Path) -> str:
    """G = a claim hop with a negated predicate_key (not / never / no); N otherwise."""
    if any(hop.negated for hop in path.claim_hops):
        return "G"
    return "N"


def matches_expected(kg: KGMemory, node: str, expected: str | None, mention: str | None) -> bool:
    if expected is not None:
        return node == expected or kg.synonym_pair(node, expected)
    if not mention:
        return False
    return name_key(mention) in kg.entity[node].keys


def _compare(
    kg: KGMemory, plan: Plan, ranked: dict[str | None, list[ScoredPath]]
) -> ComputeOutcome:
    tops = {b: ranked[b][0] for b in ("a", "b") if ranked.get(b)}
    if len(tops) < 2:
        return ComputeOutcome(None, None)
    ends = {b: tops[b].path.node for b in tops}
    parsed = {b: parse_value(kg.entity[e].normalized_value) for b, e in ends.items()}

    def value(b: str) -> CompareValue:
        info = kg.entity[ends[b]]
        kind = parsed[b][0] if parsed[b] else ("unparsed" if info.is_value else "entity")
        return CompareValue(
            entity_id=info.entity_id,
            normalized=info.normalized_value if info.is_value else info.canonical_name,
            kind=kind,
        )

    values = {b: value(b) for b in ("a", "b")}
    base = {"attribute": plan.compare_attribute, "op": plan.compare_op, "values": values}
    trace = {"ends": ends, "values": {b: v.model_dump() for b, v in values.items()}}
    if plan.compare_op == "EQUALS":
        a, b = ends["a"], ends["b"]
        keys = comparable(parsed["a"], parsed["b"]) if parsed["a"] and parsed["b"] else None
        if keys is not None:
            equal = keys[0] == keys[1]
        else:
            ea, eb = kg.entity[a], kg.entity[b]
            equal = (
                a == b
                or kg.synonym_pair(a, b)
                or ea.name_key in eb.alias_keys
                or eb.name_key in ea.alias_keys
            )
        result = CompareResult(**base, equal=equal, status="OK")
        return ComputeOutcome(result, "yes" if equal else "no", trace=trace)
    keys = comparable(parsed["a"], parsed["b"]) if parsed["a"] and parsed["b"] else None
    if keys is None or keys[0] == keys[1]:
        result = CompareResult(**base, status="NO_COMPARABLE_VALUE")
        return ComputeOutcome(result, None, ["NO_COMPARABLE_VALUE"], trace)
    a_smaller = keys[0] < keys[1]
    winner = "a" if a_smaller == (plan.compare_op == "ARGMIN") else "b"
    seed = tops[winner].path.seed_entity  # the branch's start entity, not a synonym node
    result = CompareResult(**base, winner_branch=winner, winner_entity=seed, status="OK")
    return ComputeOutcome(result, kg.name(seed), trace=trace)


def _verify(
    kg: KGMemory, plan: Plan, ranked: list[ScoredPath], expected: str | None
) -> ComputeOutcome:
    mention = plan.expected_entity_mention
    classes = {
        s.path.path_id: path_classes(s.path)
        for s in ranked
        if matches_expected(kg, s.path.node, expected, mention)
    }
    found = set(classes.values())
    if "N" in found and "G" in found:
        status = "CONFLICT"
    elif "N" in found:
        status = "SUPPORTED"
    elif "G" in found:
        status = "NEGATED"
    else:
        status = "NOT_FOUND"
    answer = {"SUPPORTED": "yes", "NEGATED": "no", "NOT_FOUND": "no"}.get(status)
    result = VerifyResult(
        expected_entity=expected,
        expected_mention=mention,
        matched_path_ids=list(classes),
        classes=classes,
        status=status,  # type: ignore[arg-type]
    )
    return ComputeOutcome(result, answer, trace={"expected": expected, "classes": classes})


def _intersect(kg: KGMemory, ranked: dict[str | None, list[ScoredPath]]) -> ComputeOutcome:
    def ends(branch: str) -> dict[str, ScoredPath]:
        best: dict[str, ScoredPath] = {}
        for s in ranked.get(branch, []):  # already sorted (-final, path_id): first wins
            best.setdefault(s.path.node, s)
        return best

    end_a, end_b = ends("a"), ends("b")
    nodes: list[IntersectionNode] = []
    for x, sa in end_a.items():
        best: IntersectionNode | None = None
        for y, sb in end_b.items():
            if x == y or kg.synonym_pair(x, y):
                score = (sa.final + sb.final) / 2
                node = IntersectionNode(
                    entity_id=x, score=score, path_id_a=sa.path_id, path_id_b=sb.path_id
                )
                if best is None or (score, sb.path_id) > (best.score, best.path_id_b):
                    best = node
        if best is not None:
            nodes.append(best)
    nodes.sort(key=lambda n: (-n.score, n.entity_id))
    trace = {
        "end_a": sorted(end_a),
        "end_b": sorted(end_b),
        "nodes": [n.model_dump() for n in nodes],
    }
    if not nodes:
        return ComputeOutcome(
            IntersectionResult(nodes=[], status="NO_INTERSECTION"), None, ["NO_INTERSECTION"], trace
        )
    return ComputeOutcome(
        IntersectionResult(nodes=nodes, status="OK"), kg.name(nodes[0].entity_id), trace=trace
    )


def compute(
    kg: KGMemory,
    plan: Plan,
    ranked: dict[str | None, list[ScoredPath]],
    expected: str | None,
    config: OnlineConfig,
) -> ComputeOutcome:
    if plan.plan_type == "LINEAR":
        top = ranked.get(None) or []
        return ComputeOutcome(None, kg.name(top[0].path.node) if top else None)
    if plan.plan_type == "PARALLEL_COMPARE":
        return _compare(kg, plan, ranked)
    if plan.plan_type == "VERIFY":
        return _verify(kg, plan, ranked.get(None) or [], expected)
    return _intersect(kg, ranked)


def scoring_trace(ranked: dict[str | None, list[ScoredPath]]) -> dict[str, Any]:
    return {
        str(branch): [
            {
                "path_id": s.path_id,
                "claim_ids": s.path.claim_ids,
                "flow_raw": s.flow_raw,
                "flow": s.flow,
                "rel_sims": [h.rel_sim for h in s.path.claim_hops],
                "semantic": s.semantic,
                "chunk_ids": [h.chunk_id for h in s.path.claim_hops],
                "chunk_sim": s.chunk_sim,
                "final": s.final,
                "rank": s.rank,
                "seed_entity": s.path.seed_entity,
                "partial": s.path.partial,
            }
            for s in paths
        ]
        for branch, paths in ranked.items()
    }


def close_multi_seed(kg: KGMemory, ranked: dict[str | None, list[ScoredPath]]) -> bool:
    """sg_triple (spec 04b 4): in one branch, the best paths of two different seeds end in
    different nodes and their Final differ by less than 0.02. Complete paths only: the end of a
    partial path is not an answer candidate (D-M24-2)."""
    for paths in ranked.values():
        best: dict[str, ScoredPath] = {}
        for s in paths:  # sorted (-final, path_id)
            if s.path.partial:
                continue
            best.setdefault(s.path.seed_entity, s)
        tops = sorted(best.values(), key=lambda s: (-s.final, s.path_id))
        if (
            len(tops) >= 2
            and tops[0].path.node != tops[1].path.node
            and tops[0].final - tops[1].final < 0.02
        ):
            return True
    return False
