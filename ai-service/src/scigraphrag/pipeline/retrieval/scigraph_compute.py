"""Deterministic SciGraph Q7 branch computation over scoped evidence paths."""

from __future__ import annotations

import re
from dataclasses import dataclass

from scigraphrag.application.ports.outbound.graph_repository import GraphPathCandidate
from scigraphrag.pipeline.retrieval.scigraph_plan import SciGraphPlan


@dataclass(frozen=True, slots=True)
class ComputedGraphAnswer:
    status: str
    answer: str | None
    paths: tuple[GraphPathCandidate, ...]
    trace: dict[str, object]


def _name_key(value: str) -> str:
    return " ".join(re.findall(r"\w+", value.casefold()))


def _parse_value(value: str) -> tuple[str, object] | None:
    normalized = value.strip().replace(",", "")
    if re.fullmatch(r"\d{4}-\d{2}-\d{2}", normalized):
        return "date", tuple(int(part) for part in normalized.split("-"))
    if re.fullmatch(r"\d{4}-\d{2}", normalized):
        return "date", tuple(int(part) for part in normalized.split("-"))
    if re.fullmatch(r"\d{4}", normalized):
        return "date", (int(normalized),)
    try:
        return "number", float(normalized)
    except ValueError:
        return None


def _comparable(first: str, second: str) -> tuple[object, object] | None:
    left, right = _parse_value(first), _parse_value(second)
    if left is None or right is None or left[0] != right[0]:
        return None
    if left[0] == "number":
        return left[1], right[1]
    left_date, right_date = left[1], right[1]
    if not isinstance(left_date, tuple) or not isinstance(right_date, tuple):
        return None
    depth = min(len(left_date), len(right_date))
    return left_date[:depth], right_date[:depth]


def _less(first: object, second: object) -> bool:
    if isinstance(first, float) and isinstance(second, float):
        return first < second
    if isinstance(first, tuple) and isinstance(second, tuple):
        return first < second
    raise ValueError("incompatible SciGraph comparison values")


def compute_scigraph_answer(
    plan: SciGraphPlan,
    branches: dict[str | None, tuple[GraphPathCandidate, ...]],
) -> ComputedGraphAnswer:
    """Q7.2-Q7.5; paths are already ranked within each branch."""
    if plan.plan_type == "LINEAR":
        ranked = branches.get(None, ())
        if not ranked:
            return ComputedGraphAnswer("NO_PATH", None, (), {})
        return ComputedGraphAnswer(
            "OK",
            ranked[0].target_name,
            ranked[:1],
            {"targetEntityId": ranked[0].target_entity_id},
        )
    if plan.plan_type == "VERIFY":
        expected = _name_key(plan.expected_entity_mention or "")
        matching = [
            path
            for path in branches.get(None, ())
            if expected
            in {
                _name_key(path.target_name),
                *(_name_key(alias) for alias in path.target_aliases),
            }
        ]
        supporting = [
            path
            for path in matching
            if not any({"not", "never", "no"} & set(key.split()) for key in path.predicate_keys)
        ]
        negating = [path for path in matching if path not in supporting]
        if supporting and negating:
            status, answer = "CONFLICT", None
        elif supporting:
            status, answer = "SUPPORTED", "yes"
        elif negating:
            status, answer = "NEGATED", "no"
        else:
            status, answer = "NOT_FOUND", "no"
        selected = tuple((*supporting[:1], *negating[:1]))
        return ComputedGraphAnswer(
            status,
            answer,
            selected,
            {
                "expected": plan.expected_entity_mention,
                "supporting": len(supporting),
                "negating": len(negating),
            },
        )
    a, b = branches.get("a", ()), branches.get("b", ())
    if not a or not b:
        status = "NO_INTERSECTION" if plan.plan_type == "CONVERGING" else "NO_PATH"
        return ComputedGraphAnswer(status, None, (), {})
    if plan.plan_type == "PARALLEL_COMPARE":
        left, right = a[0], b[0]
        compared = _comparable(left.target_name, right.target_name)
        trace: dict[str, object] = {
            "a": left.target_name,
            "b": right.target_name,
            "op": plan.compare_op,
            "attribute": plan.compare_attribute,
        }
        if plan.compare_op == "EQUALS":
            equal = (
                compared[0] == compared[1]
                if compared is not None
                else left.target_entity_id == right.target_entity_id
                or _name_key(left.target_name) == _name_key(right.target_name)
                or _name_key(left.target_name)
                in {_name_key(alias) for alias in right.target_aliases}
                or _name_key(right.target_name)
                in {_name_key(alias) for alias in left.target_aliases}
            )
            return ComputedGraphAnswer("OK", "yes" if equal else "no", (left, right), trace)
        if compared is None or compared[0] == compared[1]:
            return ComputedGraphAnswer("NO_COMPARABLE_VALUE", None, (left, right), trace)
        a_wins = _less(*compared) == (plan.compare_op == "ARGMIN")
        winner = left if a_wins else right
        trace["winnerBranch"] = "a" if a_wins else "b"
        return ComputedGraphAnswer("OK", winner.root_name, (left, right), trace)
    # CONVERGING: each branch contributes its best path to every common endpoint.
    best_a = {path.target_entity_id: path for path in reversed(a)}
    best_b = {path.target_entity_id: path for path in reversed(b)}
    matches: list[tuple[GraphPathCandidate, GraphPathCandidate]] = []
    for left in best_a.values():
        for right in best_b.values():
            names_a = {
                _name_key(left.target_name),
                *(_name_key(alias) for alias in left.target_aliases),
            }
            names_b = {
                _name_key(right.target_name),
                *(_name_key(alias) for alias in right.target_aliases),
            }
            if left.target_entity_id == right.target_entity_id or names_a & names_b:
                matches.append((left, right))
    matches.sort(key=lambda pair: (-(pair[0].score + pair[1].score) / 2, pair[0].target_entity_id))
    if not matches:
        return ComputedGraphAnswer(
            "NO_INTERSECTION",
            None,
            (),
            {"endA": sorted(best_a), "endB": sorted(best_b)},
        )
    left, right = matches[0]
    return ComputedGraphAnswer(
        "OK",
        left.target_name,
        (left, right),
        {"intersectionIds": [pair[0].target_entity_id for pair in matches[:3]]},
    )
