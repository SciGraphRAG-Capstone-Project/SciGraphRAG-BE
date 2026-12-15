"""`scigraph eval`: metric tables of one Online run (spec 08 section 3)."""

from __future__ import annotations

import csv
import io
import json
import re
from collections import Counter, defaultdict
from pathlib import Path
from statistics import fmean
from typing import Any

from scigraph.eval.metrics import normalize_gold, question_metrics
from scigraph.io.artifact import (
    ArtifactInvalid,
    load_artifact,
    read_jsonl,
    write_json_atomic,
    write_text_atomic,
)
from scigraph.online.config import OnlineStop
from scigraph.online.kg_memory import KGMemory, build_kg_memory
from scigraph.online.plan_check import q3_summary
from scigraph.online.trace import describe, safe_name

METRICS = ("em", "aic_text", "em_grounded", "em_outside", "f1", "unknown", "aic", "aip",
           "seed_recall", "wrong_seed", "chain_recall", "passage_recall", "chunk_recall",
           "plan_type_ok", "n_chunks", "chunk_chars")  # fmt: skip
PER_QUESTION_COLUMNS = ["question_id", "question_type", "pred", "gold", "em", "f1", "aic", "aip",
                        "n_chunks", "chunk_chars", "seed_recall", "chain_recall", "plan_type",
                        "plan_type_ok", "n_steps", "repaired", "multi_entity_suspect",
                        "failure_code", "graph_answer", "n_seeds", "fallback", "wrong_seed",
                        "passage_recall", "chunk_recall", "unknown", "context_kind",
                        "n_passages", "passage_chars", "n_partial_paths", "aic_text",
                        "em_grounded", "n_entity_passages"]  # fmt: skip
REPORT_KEYS = ["em", "aic_text", "em_grounded", "em_outside", "f1", "unknown", "aic", "aip",
               "seed_recall", "chain_recall", "passage_recall", "chunk_recall",
               "plan_type_ok"]  # fmt: skip
CONTEXT_KINDS = ("full", "partial", "seed", "none")  # spec 06b 6.1
PASSAGE_KINDS = ("path", "partial", "entity", "seed")  # passages[].kind (06b, 09 F7)
# spec 08 (M27): questions comparing ages; the words only (entity names are not removed, D-M27-3)
AGE_QUESTION = re.compile(r"\b(older|oldest|elder|eldest|younger|youngest)\b")
AGE_KEYS = ("em", "f1", "unknown")


def is_age_question(question: str | None) -> int | None:
    """1 / 0 for the age-comparison group; None when the question text is unknown."""
    if question is None:
        return None
    return int(AGE_QUESTION.search(question.lower()) is not None)


def run_questions(run_dir: Path) -> dict[str, str]:
    """Question texts of a SciGraph run: ``data.questions`` of its run_config.json (relative to the
    working directory); empty when absent (a PathRAG run has ``question`` in results.jsonl)."""
    path = Path(run_dir) / "run_config.json"
    config = json.loads(path.read_text(encoding="utf-8")) if path.is_file() else {}
    source = ((config.get("config") or {}).get("data") or {}).get("questions")
    if not source or not Path(source).is_file():
        return {}
    return {q["question_id"]: q["question"] for q in read_jsonl(Path(source)) if "question" in q}


def load_gold(path: Path) -> dict[str, dict[str, Any]]:
    return {g["question_id"]: g for g in map(normalize_gold, read_jsonl(Path(path)))}


def load_run_kg(run_dir: Path) -> KGMemory | None:
    """The run's KG; None for a PathRAG run (no SciGraph KG) or an artifact older than
    19/11/2026 (D-V2-3)."""
    config = json.loads((Path(run_dir) / "run_config.json").read_text(encoding="utf-8"))
    dirs = ((config.get("config") or {}).get("kg") or {}).get("artifact_dirs") or []
    if not dirs or config.get("variant") == "pathrag":
        return None
    try:
        return build_kg_memory([load_artifact(Path(d), validate=False) for d in dirs])
    except (ArtifactInvalid, OnlineStop):
        return None


def run_rows(
    run_dir: Path, gold: dict[str, dict[str, Any]], kg: KGMemory | None
) -> list[dict[str, Any]]:
    """``kg = None``: metrics that need the KG are None (as for another system's run)."""
    run_dir = Path(run_dir)
    rows = []
    max_chars = passage_max_chars(run_dir)
    questions = run_questions(run_dir)
    seen: dict[str, dict[str, Any]] = {}
    for result in read_jsonl(run_dir / "results.jsonl"):
        seen[result["question_id"]] = result  # last line wins (resumed runs)
    for qid, result in seen.items():
        if qid not in gold:
            raise ValueError(f"question {qid} has no gold line")
        trace_path = run_dir / "traces" / f"{safe_name(qid)}.json"
        trace = json.loads(trace_path.read_text(encoding="utf-8")) if trace_path.is_file() else {}
        if kg is None and result.get("variant") != "pathrag":
            result = {**result, "graph_metrics": False}
        row = question_metrics(kg or KGMemory(), result, trace, gold[qid], max_chars)
        question = result.get("question") or trace.get("question") or questions.get(qid)
        row["age_compare"] = is_age_question(question)
        rows.append(row)
    return rows


def age_table(rows: list[dict[str, Any]]) -> dict[str, Any] | None:
    """EM, F1 and unknown of the age-comparison questions (spec 08, M27); None when no row has
    its question text."""
    if all(r.get("age_compare") is None for r in rows):
        return None
    group = [r for r in rows if r.get("age_compare")]
    return {"questions": len(group), **{k: _mean(group, k) for k in AGE_KEYS}}


def passage_max_chars(run_dir: Path) -> int:
    """``answer.passage_max_chars`` of the run (2000 when absent: runs before spec 06b)."""
    path = Path(run_dir) / "run_config.json"
    config = json.loads(path.read_text(encoding="utf-8")) if path.is_file() else {}
    answer = (config.get("config") or {}).get("answer") or {}
    return int(answer.get("passage_max_chars") or 2000)


def context_table(rows: list[dict[str, Any]]) -> dict[str, dict[str, Any]] | None:
    """EM, unknown and AIP by context_kind (spec 06b 7); None for runs without context_kind."""
    if not any(r.get("context_kind") for r in rows):
        return None
    table = {}
    for kind in CONTEXT_KINDS:
        group = [r for r in rows if r.get("context_kind") == kind]
        table[kind] = {
            "questions": len(group),
            "em": _mean(group, "em"),
            "unknown": _mean(group, "unknown"),
            "aip": _mean(group, "aip"),
            "aip_n": sum(1 for r in group if r.get("aip") is not None),
        }
    return table


def passages_by_kind(rows: list[dict[str, Any]]) -> dict[str, int] | None:
    """Printed passages by ``kind`` over the run (spec 08, M28); None without passages."""
    kinds = [r["passage_kinds"] for r in rows if r.get("passage_kinds") is not None]
    if not kinds:
        return None
    total: Counter[str] = Counter()
    for k in kinds:
        total.update(k)
    return {kind: total.get(kind, 0) for kind in PASSAGE_KINDS}


def _q8b_counts(rows: list[dict[str, Any]]) -> dict[str, Any]:
    """Spec 10 section 10 for a group of questions: Q8b counts, EM / F1 / unknown before (the Q8
    answer) and after (the final answer), and the accuracy when answering (correct / not
    "unknown")."""
    used = [r for r in rows if r.get("q8b_used")]
    answered_first = [r for r in rows if not r["unknown_first"]]
    answered = [r for r in rows if not r["unknown"]]
    return {
        "questions": len(rows),
        "q8b_triggered": len(used),
        "q8b_rescued": sum(1 for r in used if r["em"] == 1),
        "q8b_wrong": sum(1 for r in used if not r["unknown"] and r["em"] == 0),
        "q8b_still_unknown": sum(1 for r in used if r["unknown"]),
        "q8b_llm_error": sum(1 for r in used if r.get("q8b_error")),
        "em_first": _mean(rows, "em_first"),
        "em": _mean(rows, "em"),
        "f1_first": _mean(rows, "f1_first"),
        "f1": _mean(rows, "f1"),
        "unknown_first": _mean(rows, "unknown_first"),
        "unknown": _mean(rows, "unknown"),
        "answered_first": len(answered_first),
        "answered": len(answered),
        "accuracy_answered_first": _mean(answered_first, "em_first"),
        "accuracy_answered": _mean(answered, "em"),
    }


def q8b_table(
    rows: list[dict[str, Any]], costs: dict[str, dict[str, Any]]
) -> dict[str, Any] | None:
    """Spec 10 section 10; None for runs without Q8b. Groups: question_type, closed / open
    (``closed``: Q8 printed an answer options block), failure_code of Q8."""
    if not any(r.get("q8b_used") for r in rows):
        return None
    used = [r for r in rows if r.get("q8b_used")]

    def groups(key: Any) -> dict[str, Any]:
        by: dict[str, list[dict[str, Any]]] = defaultdict(list)
        for r in rows:
            by[str(key(r))].append(r)
        return {k: _q8b_counts(v) for k, v in sorted(by.items())}

    return {
        **_q8b_counts(rows),
        "cost": {
            "llm_calls": len(used),
            "prompt_tokens": sum(r.get("q8b_prompt_tokens") or 0 for r in used),
            "output_tokens": sum(r.get("q8b_output_tokens") or 0 for r in used),
            "seconds": round(sum(c["seconds"].get("q8b", 0.0) for c in costs.values()), 3),
            "passages_added": sum(r.get("q8b_passages_added") or 0 for r in used),
        },
        "by_question_type": groups(lambda r: r["question_type"]),
        "by_closed": groups(lambda r: "closed" if r.get("closed") else "open"),
        "by_failure_code": groups(lambda r: r["failure_code"] or "NONE"),
    }


def _mean(rows: list[dict[str, Any]], key: str) -> float | None:
    values = [r[key] for r in rows if r.get(key) is not None]
    return round(fmean(values), 4) if values else None


def aggregate(rows: list[dict[str, Any]]) -> dict[str, Any]:
    out: dict[str, Any] = {"questions": len(rows)}
    for key in METRICS:
        out[key] = _mean(rows, key)
        out[f"{key}_n"] = sum(1 for r in rows if r.get(key) is not None)
    return out


def evaluate_run(run_dir: Path, gold_path: Path, *, kg: KGMemory | None = None) -> dict[str, Any]:
    run_dir = Path(run_dir)
    gold = load_gold(gold_path)
    kg = kg or load_run_kg(run_dir)
    rows = run_rows(run_dir, gold, kg)
    config = json.loads((run_dir / "run_config.json").read_text(encoding="utf-8"))
    by_type: dict[str, list[dict[str, Any]]] = defaultdict(list)
    for r in rows:
        by_type[str(r["question_type"])].append(r)
    costs = {c["question_id"]: c for c in read_jsonl(run_dir / "cost.jsonl")}
    verify = Counter(
        (r["verify_status"], str(r["gold"]).strip().lower())
        for r in rows
        if r["plan_type"] == "VERIFY"
    )
    overall = {
        "run_id": config["run_id"],
        "variant": config.get("variant"),
        **aggregate(rows),
        "failure_codes": dict(sorted(Counter(r["failure_code"] or "NONE" for r in rows).items())),
        "plan_types": dict(sorted(Counter(r["plan_type"] or "NONE" for r in rows).items())),
        "verify_matrix": {f"{s}|{g}": n for (s, g), n in sorted(verify.items(), key=str)},
        "qwen_differs_from_code": sum(r.get("qwen_differs_from_code") or 0 for r in rows),
        "context_overflow": sum(r.get("context_overflow") or 0 for r in rows),
        "seeds": seed_metrics(rows),
        "q3": q3_summary([r.get("q3") for r in rows]) if any(r.get("q3") for r in rows) else None,
        "linear_steps_by_type": linear_steps_by_type(rows),
        "context_kind": context_table(rows),
        "passages_by_kind": passages_by_kind(rows),
        "age_compare": age_table(rows),
        "index_cost": _index_cost(run_dir),
        "q8b": q8b_table(rows, costs),  # spec 10 section 10 (None without Q8b)
        "cost": {
            "llm_calls": describe([c["llm_calls"] for c in costs.values()]),
            "prompt_tokens": describe([c["prompt_tokens"] for c in costs.values()]),
            "output_tokens": describe([c["output_tokens"] for c in costs.values()]),
            "seconds": describe([c["seconds"].get("total", 0.0) for c in costs.values()]),
        },
    }
    out_dir = run_dir / "eval"
    write_json_atomic(out_dir / "metrics_overall.json", overall, pretty=True)
    type_rows = {qtype: aggregate(items) for qtype, items in sorted(by_type.items())}
    type_table = [
        {"question_type": t, **{k: v[k] for k in ("questions", *METRICS)}}
        for t, v in type_rows.items()
    ]
    columns = ["question_type", "questions", *METRICS]
    write_text_atomic(out_dir / "metrics_by_type.csv", _csv(columns, type_table))
    write_text_atomic(out_dir / "per_question.csv", _csv(PER_QUESTION_COLUMNS, rows))
    converging = [r for r in rows if r["plan_type"] == "CONVERGING"]
    write_text_atomic(out_dir / "report.md", _report(overall, type_rows, converging))
    return {"overall": overall, "by_type": type_rows, "rows": rows}


def _index_cost(run_dir: Path) -> dict[str, Any] | None:
    """PathRAG: the index build cost (index_report.json), reported apart from the questions."""
    path = run_dir / "index_report.json"
    if not path.is_file():
        return None
    report = json.loads(path.read_text(encoding="utf-8"))
    keys = ("llm_calls", "prompt_tokens", "output_tokens", "seconds", "entities", "relations")
    return {k: report.get(k) for k in keys}


def linear_steps_by_type(rows: list[dict[str, Any]]) -> dict[str, dict[str, int]]:
    """question_type x number of steps (1-4) of the accepted LINEAR plans (spec 08 section 3)."""
    table: dict[str, dict[str, int]] = {}
    for r in rows:
        if r.get("plan_type") == "LINEAR" and r.get("n_steps"):
            cells = table.setdefault(str(r["question_type"]), {str(n): 0 for n in (1, 2, 3, 4)})
            cells[str(r["n_steps"])] = cells.get(str(r["n_steps"]), 0) + 1
    return dict(sorted(table.items()))


def seed_metrics(rows: list[dict[str, Any]]) -> dict[str, Any]:
    """Seed metrics of a SciGraph run; the sg_triple extras of spec 04b section 8."""
    graph = [r for r in rows if r.get("n_seeds") is not None]
    if not graph:
        return {}
    out: dict[str, Any] = {
        "no_seed_entity": sum(1 for r in graph if r.get("failure_code") == "NO_SEED_ENTITY"),
        "seed_recall": _mean(graph, "seed_recall"),
        "wrong_seed": _mean(graph, "wrong_seed"),
    }
    for n in (1, 2):
        group = [r for r in graph if r.get("n_seeds") == n]
        out[f"wrong_seed_{n}_seed"] = _mean(group, "wrong_seed")
    if any(r.get("variant") == "sg_triple" for r in graph):
        close = [r for r in graph if r.get("close_multi_seed")]
        out.update(
            {
                "two_seeds_rate": round(sum(r["n_seeds"] >= 2 for r in graph) / len(graph), 4),
                "fallback_rate": round(sum(bool(r.get("fallback")) for r in graph) / len(graph), 4),
                "scored_seeds": sum(r.get("scored_seeds") or 0 for r in graph),
                "close_multi_seed": len(close),
                "close_multi_seed_em": _mean(close, "em"),
            }
        )
    return out


def _csv(columns: list[str], rows: list[dict[str, Any]]) -> str:
    buffer = io.StringIO()
    writer = csv.DictWriter(buffer, fieldnames=columns, extrasaction="ignore", lineterminator="\n")
    writer.writeheader()
    for row in rows:
        writer.writerow({k: "" if row.get(k) is None else row.get(k) for k in columns})
    return buffer.getvalue()


def _fmt(value: Any) -> str:
    if value is None:
        return "–"
    return f"{value:.3f}" if isinstance(value, float) else str(value)


def _nonzero(counts: dict[str, int]) -> str:
    return ", ".join(f"{k} {v}" for k, v in counts.items() if v) or "none"


def _q3_lines(q3: dict[str, Any], questions: int) -> list[str]:
    """Q3 statistics (spec 08 section 3; counts are questions)."""
    rate = round(q3["repair_calls"] / questions, 4) if questions else None
    success = round(q3["repair_success"] / q3["repair_calls"], 4) if q3["repair_calls"] else None
    return [
        "## Q3 plan checks",
        "",
        f"- questions with a repair call: {q3['repair_calls']} (rate {_fmt(rate)})",
        f"- repaired successfully: {q3['repair_success']} (share of repair calls {_fmt(success)})",
        f"- PLAN_INVALID: {q3['plan_invalid']}",
        f"- first-output errors by check: {_nonzero(q3['errors_first_by_check'])}",
        f"- first-output errors by code: {_nonzero(q3['errors_first_by_code'])}",
        f"- errors after repair by code: {_nonzero(q3['errors_after_by_code'])}",
        f"- auto-fixes by code: {_nonzero(q3['auto_fixes_by_code'])}",
        f"- age comparison (Q3.7): {q3.get('age_compare') or 'not recorded'}",
        f"- questions with dropped constraints: {q3['dropped_constraints']}",
        f"- multi_entity_suspect: {q3['multi_entity_suspect']}",
        f"- accepted LINEAR plans by steps: {q3['linear_steps_hist']}",
    ]


Q8B_COLUMNS = ("questions", "q8b_triggered", "q8b_rescued", "q8b_wrong", "q8b_still_unknown",
               "em_first", "em", "unknown_first", "unknown", "accuracy_answered_first",
               "accuracy_answered")  # fmt: skip


def _q8b_lines(q8b: dict[str, Any]) -> list[str]:
    head = "| group | " + " | ".join(Q8B_COLUMNS) + " |"
    rule = "|" + "---|" * (len(Q8B_COLUMNS) + 1)

    def row(name: str, cells: dict[str, Any]) -> str:
        return f"| {name} | " + " | ".join(_fmt(cells[k]) for k in Q8B_COLUMNS) + " |"

    lines = ["## Q8b (spec 10; before = Q8 answer, after = final answer)", "", head, rule]
    lines.append(row("**all**", q8b))
    for title, key in (("question_type", "by_question_type"), ("closed / open", "by_closed"),
                       ("Q8 failure_code", "by_failure_code")):  # fmt: skip
        lines += ["", f"By {title}:", "", head, rule]
        lines += [row(name, cells) for name, cells in q8b[key].items()]
    cost = q8b["cost"]
    lines += ["", f"- Q8b cost: {cost['llm_calls']} LLM calls, prompt tokens "
              f"{cost['prompt_tokens']}, output tokens {cost['output_tokens']}, "
              f"{cost['seconds']} s, {cost['passages_added']} passages added; "
              f"LLM errors {q8b['q8b_llm_error']}"]  # fmt: skip
    return lines


def _report(overall: dict, type_rows: dict, converging: list[dict[str, Any]]) -> str:
    keys = REPORT_KEYS
    head = "| question_type | n | " + " | ".join(keys) + " |"
    rule = "|" + "---|" * (len(keys) + 2)
    lines = [f"# Eval {overall['run_id']}", "", head, rule]
    lines.append("| **all** | " + str(overall["questions"]) + " | "
                 + " | ".join(_fmt(overall[k]) for k in keys) + " |")  # fmt: skip
    for qtype, agg in type_rows.items():
        lines.append(
            f"| {qtype} | {agg['questions']} | " + " | ".join(_fmt(agg[k]) for k in keys) + " |"
        )
    age = overall.get("age_compare")
    if age:
        lines += ["", "## Age comparison (older/younger)", ""]
        lines += ["| group | n | em | f1 | unknown |", "|---|---|---|---|---|"]
        lines.append(f"| age_compare | {age['questions']} | {_fmt(age['em'])} | "
                     f"{_fmt(age['f1'])} | {_fmt(age['unknown'])} |")  # fmt: skip
    if converging:
        agg = aggregate(converging)
        cells = " | ".join(_fmt(agg[k]) for k in keys)
        lines += ["", "## CONVERGING (separate table)", "", head, rule]
        lines.append(f"| CONVERGING | {agg['questions']} | {cells} |")
    lines += ["", "## Failure codes", ""]
    lines += [f"- {code}: {n}" for code, n in overall["failure_codes"].items()]
    lines += ["", "## Plan types", ""] + [f"- {t}: {n}" for t, n in overall["plan_types"].items()]
    if overall["verify_matrix"]:
        lines += ["", "## VERIFY status x gold", ""]
        lines += [f"- {k}: {n}" for k, n in overall["verify_matrix"].items()]
    if overall["seeds"]:
        lines += ["", "## Seeds", ""] + [f"- {k}: {_fmt(v)}" for k, v in overall["seeds"].items()]
    if overall.get("q3"):
        lines += ["", *_q3_lines(overall["q3"], overall["questions"])]
    if overall.get("passages_by_kind"):
        lines += ["", "## Passages by kind", ""]
        lines += [f"- {kind}: {n}" for kind, n in overall["passages_by_kind"].items()]
    if overall.get("context_kind"):
        lines += ["", "## Context kind (spec 06b)", ""]
        lines += ["| context_kind | n | em | unknown | aip |", "|---|---|---|---|---|"]
        for kind, cells in overall["context_kind"].items():
            lines.append(f"| {kind} | {cells['questions']} | {_fmt(cells['em'])} | "
                         f"{_fmt(cells['unknown'])} | {_fmt(cells['aip'])} |")  # fmt: skip
    if overall.get("linear_steps_by_type"):
        lines += ["", "## LINEAR steps by question type", ""]
        lines += ["| question_type | 1 | 2 | 3 | 4 |", "|---|---|---|---|---|"]
        for qtype, cells in overall["linear_steps_by_type"].items():
            lines.append(f"| {qtype} | " + " | ".join(str(cells[str(n)]) for n in (1, 2, 3, 4))
                         + " |")  # fmt: skip
    lines += [
        "",
        f"- Qwen answer differs from the code result: {overall['qwen_differs_from_code']}",
    ]
    lines += [f"- CONTEXT_OVERFLOW: {overall['context_overflow']}"]
    if overall.get("q8b"):
        lines += ["", *_q8b_lines(overall["q8b"])]
    cost = overall["cost"]
    lines += ["", "## Cost (mean / median / p95)", ""]
    for key in ("llm_calls", "prompt_tokens", "output_tokens", "seconds"):
        c = cost[key]
        lines.append(f"- {key}: {c['mean']} / {c['median']} / {c['p95']} (total {c['total']})")
    return "\n".join(lines) + "\n"
