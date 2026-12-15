"""Q3: plan checks K1-K6 (codes P01-P16) and at most one repair call (spec 03 Q3, 27/11/2026).

Order of every check (first output and after the repair call):

1. parse + schema (K1: P01, P02 = plan_type not in ``plan.enabled_types``); any K1 error stops;
2. auto-fixes (K6: P06a, P14, P15, P16 = age comparison, Q3.7), written to ``auto_fixes``;
3. K2-K5 (P03-P12), every error collected;
4. constraints not written in the question are dropped (P13, not an error to repair).

The trace keeps the P codes; ``CHECK_OF_CODE`` maps them to K1-K6 for statistics. Code only
checks the structure of the plan; whether Qwen picked the right plan type is measured by the
evaluation (spec 08).
"""

from __future__ import annotations

import json
import re
from dataclasses import dataclass, field
from typing import Any

from pydantic import ValidationError

from scigraph.ids import h, sha256_text
from scigraph.online.config import PLAN_TYPES, OnlineConfig
from scigraph.online.llm_calls import CallInfo, parse_json_object
from scigraph.online.models import AutoFix, Constraint, Plan, PlanAudit, Step
from scigraph.online.planner import PLAN_SCHEMA, Planner
from scigraph.online.textkey import contains_key, name_key

SINGLE_CHAIN = ("LINEAR", "VERIFY")
TWO_BRANCH = ("PARALLEL_COMPARE", "CONVERGING")

# Spec 03 Q3.2: P code -> check group (K1-K6). P13 belongs to K5 but is never a repair error.
CHECK_OF_CODE = {
    "P01": "K1", "P02": "K1",
    "P03": "K2",
    "P04": "K3", "P05": "K3", "P06": "K3", "P12": "K3",
    "P07": "K4", "P08": "K4", "P09": "K4",
    "P10": "K5", "P11": "K5", "P13": "K5",
    "P06a": "K6", "P14": "K6", "P15": "K6", "P16": "K6",
}  # fmt: skip
REPAIR_CODES = ("P01", "P02", "P03", "P04", "P05", "P06", "P07", "P08", "P09", "P10", "P11", "P12")
REPAIR_CHECKS = ("K1", "K2", "K3", "K4", "K5")
AUTO_FIX_CODES = ("P06a", "P14", "P15", "P16")
# Q3.7 (P16): older = earlier birth date (ARGMIN), younger = later birth date (ARGMAX)
OLD_WORDS = re.compile(r"\b(older|oldest|elder|eldest)\b")
YOUNG_WORDS = re.compile(r"\b(younger|youngest)\b")
BIRTH_WORDS = re.compile(r"\b(born|birth)\b")
AGE_COUNTERS = ("questions", "fixed", "already_ok", "both_words", "no_birth_step")


# --- minimal JSON-schema validation (the subset PLAN_SCHEMA uses) ---------------------------------
_TYPES = {
    "object": dict,
    "array": list,
    "string": str,
    "null": type(None),
}


def schema_errors(value: Any, schema: dict[str, Any], path: str = "plan") -> list[str]:
    errors: list[str] = []
    if "enum" in schema and value not in schema["enum"]:
        allowed = ", ".join("null" if v is None else str(v) for v in schema["enum"])
        return [f"{path} must be one of {allowed}"]
    expected = schema.get("type")
    if expected is not None:
        names = expected if isinstance(expected, list) else [expected]
        if not any(isinstance(value, _TYPES[n]) for n in names):
            return [f"{path} must be of type {' or '.join(names)}"]
    if isinstance(value, dict):
        props = schema.get("properties", {})
        for key in schema.get("required", []):
            if key not in value:
                errors.append(f"{path}.{key} is required")
        if schema.get("additionalProperties") is False:
            for key in value:
                if key not in props:
                    errors.append(f"{path}.{key} is not allowed")
        for key, sub in props.items():
            if key in value:
                errors += schema_errors(value[key], sub, f"{path}.{key}")
    if isinstance(value, list):
        if "minItems" in schema and len(value) < schema["minItems"]:
            errors.append(f"{path} needs at least {schema['minItems']} items")
        if "maxItems" in schema and len(value) > schema["maxItems"]:
            errors.append(f"{path} allows at most {schema['maxItems']} items")
        if "items" in schema:
            for i, item in enumerate(value):
                errors += schema_errors(item, schema["items"], f"{path}[{i}]")
    if isinstance(value, str):
        if "minLength" in schema and len(value) < schema["minLength"]:
            errors.append(f"{path} must have at least {schema['minLength']} characters")
        if "pattern" in schema and not re.search(schema["pattern"], value):
            errors.append(f"{path} must match {schema['pattern']}")
    return errors


# --- Q3.1 normalization ---------------------------------------------------------------------------
def _strip(value: Any) -> Any:
    if isinstance(value, str):
        return value.strip()
    if isinstance(value, list):
        return [_strip(v) for v in value]
    if isinstance(value, dict):
        return {k: _strip(v) for k, v in value.items()}
    return value


def normalize_raw_plan(raw: dict[str, Any]) -> dict[str, Any]:
    plan = _strip(raw)
    if isinstance(plan.get("compare_op"), str):
        plan["compare_op"] = plan["compare_op"].upper()
    return plan


def in_question(text: str, question: str) -> bool:
    """Q3.1: ``contains_key(question, text)`` (name_key, word boundaries)."""
    return contains_key(question, text)


def has_variable(text: str, variable: str) -> bool:
    return re.search(re.escape(variable) + r"(?![a-z0-9_])", text) is not None


def is_variable(text: str) -> bool:
    return text.startswith("?")


def code_of(message: str) -> str:
    """ "P07: message" -> "P07"."""
    return message.split(":", 1)[0].strip()


def multi_entity_suspect(raw: dict[str, Any] | None) -> bool:
    """Q3.2 flag (not an error): the first output has >= 3 different non-null ``branch`` values
    (out-of-enum values such as "c" count) or >= 3 root steps (``depends_on == []``)."""
    if not isinstance(raw, dict) or not isinstance(raw.get("steps"), list):
        return False
    steps = [s for s in _strip(raw["steps"]) if isinstance(s, dict)]
    branches = {repr(s["branch"]) for s in steps if s.get("branch") is not None}
    roots = sum(1 for s in steps if s.get("depends_on") == [])
    return len(branches) >= 3 or roots >= 3


# --- Q3.2 -----------------------------------------------------------------------------------------
@dataclass
class CheckResult:
    errors: list[str]  # "Sửa" errors, "P07: message"
    plan: Plan | None
    dropped_constraints: list[str] = field(default_factory=list)
    auto_fixes: list[AutoFix] = field(default_factory=list)
    age_compare: list[str] = field(default_factory=list)  # Q3.7 counters raised by this plan


def _format_errors(data: dict[str, Any], config: OnlineConfig) -> list[str]:
    """K1: P01 (JSON schema, duplicate step_id) and P02 (a known plan_type that is not enabled:
    the schema enum of plan_type is ``plan.enabled_types``)."""
    errors = [f"P01: {p}." for p in schema_errors(data, PLAN_SCHEMA)[:8]]
    step_ids = [s.get("step_id") for s in data.get("steps", []) if isinstance(s, dict)]
    if isinstance(data.get("steps"), list) and len(step_ids) != len(set(step_ids)):
        errors.append("P01: plan.steps has duplicate step_id values.")
    t = data.get("plan_type")
    if t in PLAN_TYPES and t not in config.plan.enabled_types:
        errors.append(
            f'P02: plan_type "{t}" is not allowed; '
            f"use one of {', '.join(config.plan.enabled_types)}."
        )
    return errors


def _auto_fix(plan: Plan) -> tuple[Plan, list[AutoFix]]:
    """K6: P06a (depends_on of a step that starts from the previous step's variable), then P14
    (variables in semantic_search_text), then P15 (answer_variable of a single-chain plan)."""
    fixes: list[AutoFix] = []
    depends: dict[str, list[str]] = {s.step_id: list(s.depends_on) for s in plan.steps}
    for chain in plan.chains().values():
        for previous, step in zip(chain, chain[1:], strict=False):
            if step.source_entity_mention == previous.target_variable and depends[step.step_id] != [
                previous.step_id
            ]:
                fixes.append(
                    AutoFix(
                        code="P06a",
                        step_id=step.step_id,
                        before=depends[step.step_id],
                        after=[previous.step_id],
                    )
                )
                depends[step.step_id] = [previous.step_id]
    steps: list[Step] = []
    for s in plan.steps:
        text = s.semantic_search_text
        source = s.source_entity_mention
        if depends[s.step_id] and is_variable(source) and not has_variable(text, source):
            text = f"{source} {text}"
        if not has_variable(text, s.target_variable):
            text = f"{text} {s.target_variable}"
        if text != s.semantic_search_text:
            fixes.append(
                AutoFix(code="P14", step_id=s.step_id, before=s.semantic_search_text, after=text)
            )
        steps.append(
            s.model_copy(update={"depends_on": depends[s.step_id], "semantic_search_text": text})
        )
    update: dict[str, Any] = {"steps": steps}
    if plan.plan_type in SINGLE_CHAIN and steps:
        target = steps[-1].target_variable
        if plan.answer_variable != target:
            fixes.append(
                AutoFix(
                    code="P15", step_id=steps[-1].step_id, before=plan.answer_variable, after=target
                )
            )
            update["answer_variable"] = target
    return plan.model_copy(update=update), fixes


def remove_word_bounded(text: str, mention: str) -> str:
    """Q3.7: ``name_key(text)`` without every word-bounded occurrence of ``name_key(mention)``."""
    key = name_key(text)
    k = name_key(mention)
    if not k:
        return key
    return re.sub(r"(?<!\w)" + re.escape(k) + r"(?!\w)", " ", key)


def fix_age_compare(question: str, plan: Plan) -> tuple[Plan, list[AutoFix], list[str]]:
    """Q3.7 (P16): the direction of an age comparison. ``compare_op`` is defined on the compared
    value (a birth date), so "older" is ARGMIN and "younger" ARGMAX. The source entities of the
    root steps are removed from the question first (a film called "The Older Brother").
    Returns the plan, the P16 fix (at most one) and the Q3.7 counters this question raises."""
    if plan.plan_type != "PARALLEL_COMPARE" or plan.compare_op not in ("ARGMIN", "ARGMAX"):
        return plan, [], []
    q = question
    for st in plan.steps:
        if not st.depends_on:
            q = remove_word_bounded(q, st.source_entity_mention)
    q = name_key(q).lower()
    old, young = OLD_WORDS.search(q), YOUNG_WORDS.search(q)
    if bool(old) == bool(young):  # no age word, or both words
        return plan, [], ["both_words"] if old else []
    counters = ["questions"]
    want = "ARGMIN" if old else "ARGMAX"
    chains = plan.chains()
    if not any(
        chains.get(b) and BIRTH_WORDS.search(chains[b][-1].semantic_search_text.lower())
        for b in ("a", "b")
    ):
        counters.append("no_birth_step")  # recorded only; compare_op is still fixed
    if plan.compare_op == want:
        return plan, [], [*counters, "already_ok"]
    fix = AutoFix(code="P16", step_id=None, before=plan.compare_op, after=want)
    return plan.model_copy(update={"compare_op": want}), [fix], [*counters, "fixed"]


def _rules(plan: Plan, question: str, config: OnlineConfig) -> list[str]:  # noqa: C901
    """K2-K5 (P03-P12): every error of the plan."""
    e: list[str] = []
    t = plan.plan_type
    chains = plan.chains()
    steps_cfg = config.plan.steps
    # K2 P03
    if t in SINGLE_CHAIN:
        lo, hi = steps_cfg.LINEAR if t == "LINEAR" else steps_cfg.VERIFY
        if not lo <= len(plan.steps) <= hi:
            e.append(f"P03: a {t} plan needs {lo} to {hi} steps, got {len(plan.steps)}.")
    else:
        lo, hi = (
            steps_cfg.PARALLEL_COMPARE_per_branch
            if t == "PARALLEL_COMPARE"
            else steps_cfg.CONVERGING_per_branch
        )
        for b, chain in chains.items():
            if not lo <= len(chain) <= hi:
                e.append(
                    f'P03: branch "{b}" of a {t} plan needs {lo} to {hi} steps, got {len(chain)}.'
                )
    # K3 P04 / P05
    if t in SINGLE_CHAIN:
        for s in plan.steps:
            if s.branch is not None:
                e.append(
                    f'P04: a {t} plan must not use branches (step {s.step_id} has "{s.branch}").'
                )
        roots = [s for s in plan.steps if not s.depends_on]
        if len(roots) != 1:
            e.append(
                f"P04: a {t} plan needs exactly one root step (no depends_on), found {len(roots)}."
            )
    else:
        for s in plan.steps:
            if s.branch not in ("a", "b"):
                e.append(f'P05: step {s.step_id} must have branch "a" or "b".')
        for b, chain in chains.items():
            if not chain:
                e.append(f'P05: the plan needs steps in branch "{b}".')
                continue
            roots = [s for s in chain if not s.depends_on]
            if len(roots) != 1:
                e.append(f'P05: branch "{b}" needs exactly one root step, found {len(roots)}.')
    # K3 P06
    for chain in chains.values():
        for previous, step in zip(chain, chain[1:], strict=False):
            if step.depends_on != [previous.step_id] or (
                step.source_entity_mention != previous.target_variable
            ):
                e.append(
                    f'P06: step {step.step_id} must have depends_on ["{previous.step_id}"] and '
                    f"start from {previous.target_variable}."
                )
    last = {b: chain[-1] for b, chain in chains.items() if chain}
    # K4 P07
    if t == "PARALLEL_COMPARE":
        if plan.compare_op is None:
            e.append("P07: a PARALLEL_COMPARE plan needs compare_op (ARGMIN, ARGMAX or EQUALS).")
        elif plan.compare_op != "EQUALS":
            for b, step in last.items():
                if step.answer_kind != "value":
                    e.append(
                        f'P07: the last step of branch "{b}" must have answer_kind "value" for '
                        f"{plan.compare_op}."
                    )
    # K4 P08
    roots_all = [s for s in plan.steps if not s.depends_on]
    if t == "VERIFY":
        expected = plan.expected_entity_mention
        if not expected:
            e.append("P08: a VERIFY plan needs expected_entity_mention.")
        else:
            if not in_question(expected, question):
                e.append(f'P08: expected entity "{expected}" is not written in the question.')
            if roots_all and name_key(expected) == name_key(roots_all[0].source_entity_mention):
                e.append(
                    f'P08: expected entity "{expected}" must not be the source of the root step.'
                )
        if plan.steps and plan.steps[-1].answer_kind != "entity":
            e.append('P08: the last step of a VERIFY plan must have answer_kind "entity".')
    # K4 P09
    if t == "CONVERGING":
        targets = {step.target_variable for step in last.values()}
        if len(last) != 2 or len(targets) != 1 or plan.answer_variable not in targets:
            e.append(
                "P09: the last steps of both branches must end in the same target_variable, "
                "equal to answer_variable."
            )
        for b, step in last.items():
            if step.answer_kind != "entity":
                e.append(f'P09: the last step of branch "{b}" must have answer_kind "entity".')
    # K5 P10
    for s in roots_all:
        if not in_question(s.source_entity_mention, question):
            e.append(
                f'P10: source entity "{s.source_entity_mention}" is not written in the question.'
            )
    # K5 P11
    if t in TWO_BRANCH:
        starts = [
            name_key(next(s for s in chain if not s.depends_on).source_entity_mention)
            for chain in chains.values()
            if any(not s.depends_on for s in chain)
        ]
        if len(starts) == 2 and starts[0] == starts[1]:
            e.append("P11: the two branches must start from different entities.")
    # K3 P12
    assigned: set[str] = set()
    for s in plan.steps:
        if is_variable(s.source_entity_mention) and s.source_entity_mention not in assigned:
            e.append(f"P12: step {s.step_id} uses {s.source_entity_mention} before it is assigned.")
        assigned.add(s.target_variable)
    return e


def _drop_constraints(plan: Plan, question: str) -> tuple[Plan, list[str]]:
    """P13: constraints whose value is not written in the question are dropped."""
    dropped: list[str] = []
    steps: list[Step] = []
    for s in plan.steps:
        kept: list[Constraint] = []
        for c in s.constraints:
            if in_question(c.value, question):
                kept.append(c)
            else:
                dropped.append(f"{s.step_id}:{c.type}={c.value}")
        steps.append(s.model_copy(update={"constraints": kept}))
    return plan.model_copy(update={"steps": steps}), dropped


def check_plan(raw: dict[str, Any] | None, question: str, config: OnlineConfig) -> CheckResult:
    """Q3.2 on one raw output: K1, then K6, K2-K5 and P13 (see the module docstring)."""
    if raw is None:
        return CheckResult(["P01: the output is not a valid JSON object."], None)
    data = normalize_raw_plan(raw)
    problems = _format_errors(data, config)
    if problems:
        return CheckResult(problems, None)
    try:
        plan = Plan.model_validate(data)
    except ValidationError as exc:  # pragma: no cover - the schema covers the model
        return CheckResult([f"P01: {exc.errors()[0]['msg']}."], None)
    plan, fixes = _auto_fix(plan)
    plan, age_fixes, age = fix_age_compare(question, plan)
    errors = _rules(plan, question, config)
    plan, dropped = _drop_constraints(plan, question)
    return CheckResult(errors, plan, dropped, fixes + age_fixes, age)


# --- Q2 + Q3 --------------------------------------------------------------------------------------
@dataclass
class PlanOutcome:
    plan: Plan | None
    audit: PlanAudit
    plan_id: str | None
    calls: list[CallInfo]

    def trace(self) -> dict[str, Any]:
        return {
            "decomposition": self.calls[0].trace() if self.calls else None,
            "plan_audit": {
                **self.audit.model_dump(mode="json"),
                "plan_id": self.plan_id,
                "repair_call": self.calls[1].trace() if len(self.calls) > 1 else None,
                "plan": self.plan.model_dump(mode="json") if self.plan else None,
            },
        }


def plan_and_check(
    planner: Planner, config: OnlineConfig, question_id: str, question: str
) -> PlanOutcome:
    calls = [planner.decompose(question_id, question)]
    if calls[0].error_code == "LLM_CALL_FAILED":
        audit = PlanAudit(
            errors_first=[],
            repaired=False,
            errors_after_repair=[],
            dropped_constraints=[],
            status="PLAN_INVALID",
            reason="LLM_ERROR",
        )
        return PlanOutcome(None, audit, None, calls)
    raw_first = parse_json_object(calls[0].raw_output)
    first = check_plan(raw_first, question, config)
    result = first
    repaired = False
    reason = None
    repairs_left = config.plan.max_repair_calls
    while result.errors and repairs_left > 0:
        repairs_left -= 1
        previous = calls[-1].raw_output or ""
        parsed = parse_json_object(previous)
        if parsed is not None:
            previous = json.dumps(parsed, ensure_ascii=False)
        call = planner.repair(question_id, question, previous, result.errors)
        calls.append(call)
        repaired = True
        if call.error_code == "LLM_CALL_FAILED":
            reason = "LLM_ERROR"
            break
        result = check_plan(parse_json_object(call.raw_output), question, config)
    ok = not result.errors and reason is None
    audit = PlanAudit(
        errors_first=first.errors,
        repaired=repaired,
        errors_after_repair=result.errors if repaired else [],
        dropped_constraints=result.dropped_constraints if ok else [],
        status="OK" if ok else "PLAN_INVALID",
        auto_fixes=result.auto_fixes if ok else [],
        age_compare=result.age_compare if ok else [],
        multi_entity_suspect=multi_entity_suspect(raw_first),
        reason=reason,
    )
    plan_id = "PLN_" + h(question_id, sha256_text(calls[-1].raw_output or ""))
    return PlanOutcome(result.plan if ok else None, audit, plan_id, calls)


# --- Q3.6 statistics ------------------------------------------------------------------------------
def q3_record(audit: dict[str, Any] | None) -> dict[str, Any] | None:
    """One question's Q3 facts from its trace ``plan_audit`` (also runs before 27/11/2026, whose
    ``auto_fixes`` are "P14: ..." strings). None without a plan audit (PathRAG)."""
    if not audit:
        return None
    plan = audit.get("plan") or {}
    fixes = [f.get("code") if isinstance(f, dict) else code_of(str(f))
             for f in audit.get("auto_fixes") or []]  # fmt: skip
    return {
        "status": audit.get("status"),
        "reason": audit.get("reason"),
        "repaired": bool(audit.get("repaired")),
        "errors_first": sorted({code_of(m) for m in audit.get("errors_first") or []}),
        "errors_after": sorted({code_of(m) for m in audit.get("errors_after_repair") or []}),
        "auto_fixes": sorted(set(fixes)),
        "age_compare": sorted(set(audit.get("age_compare") or [])),  # Q3.7; [] before M27
        "dropped_constraints": len(audit.get("dropped_constraints") or []),
        "multi_entity_suspect": bool(audit.get("multi_entity_suspect")),
        "plan_type": plan.get("plan_type"),
        "n_steps": len(plan.get("steps") or []) or None,
    }


def q3_summary(records: list[dict[str, Any] | None]) -> dict[str, Any]:
    """The ``q3`` block of summary.json (spec 03 Q3.6): counts are numbers of questions (several
    errors of one code in one question count once). ``plan_invalid`` counts failure_code
    PLAN_INVALID (an unreachable model is LLM_ERROR, counted in failure_codes)."""
    rows = [r for r in records if r]
    first_codes = [set(r["errors_first"]) for r in rows]
    return {
        "repair_calls": sum(1 for r in rows if r["repaired"]),
        "repair_success": sum(
            1
            for r, codes in zip(rows, first_codes, strict=True)
            if r["repaired"] and r["status"] == "OK" and codes & set(REPAIR_CODES)
        ),  # fmt: skip
        "plan_invalid": sum(
            1 for r in rows if r["status"] == "PLAN_INVALID" and r["reason"] != "LLM_ERROR"
        ),
        "errors_first_by_check": {
            k: sum(1 for codes in first_codes if any(CHECK_OF_CODE.get(c) == k for c in codes))
            for k in REPAIR_CHECKS
        },
        "errors_first_by_code": {c: sum(c in codes for codes in first_codes) for c in REPAIR_CODES},
        "errors_after_by_code": {
            c: sum(c in r["errors_after"] for r in rows) for c in REPAIR_CODES
        },
        "auto_fixes_by_code": {c: sum(c in r["auto_fixes"] for r in rows) for c in AUTO_FIX_CODES},
        "age_compare": {
            k: sum(k in (r.get("age_compare") or []) for r in rows) for k in AGE_COUNTERS
        },
        "dropped_constraints": sum(1 for r in rows if r["dropped_constraints"]),
        "multi_entity_suspect": sum(1 for r in rows if r["multi_entity_suspect"]),
        "linear_steps_hist": {
            str(n): sum(
                1
                for r in rows
                if r["status"] == "OK" and r["plan_type"] == "LINEAR" and r["n_steps"] == n
            )
            for n in (1, 2, 3, 4)
        },
    }
