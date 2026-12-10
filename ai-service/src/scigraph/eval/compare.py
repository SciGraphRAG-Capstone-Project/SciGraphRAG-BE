"""`scigraph eval-compare` (spec 08 sections 3.2 and 4): PathRAG, SG-node and SG-triple.

Roles since 26/11/2026 (spec 00): PathRAG is the outside baseline, SG-node the control, SG-triple
the proposed method. Columns follow that order with the role in the header. Pairs: primary
PathRAG → SG-triple, analysis SG-node → SG-triple, secondary PathRAG → SG-node; Holm over the 3
pairs, per metric.

Refuses runs with different question lists, an SG-node / SG-triple pair whose run_config differs
in anything but ``run.variant``, and runs with a different ``llm.model``, ``llm.num_ctx`` or
``embedding.revision``.
"""

from __future__ import annotations

import copy
import json
from collections import defaultdict
from pathlib import Path
from typing import Any

from scigraph.eval.report import _fmt, _mean, evaluate_run
from scigraph.eval.stats import holm, mcnemar, paired_bootstrap
from scigraph.io.artifact import write_json_atomic, write_text_atomic

# AIC-text, grounded EM and EM outside the context next to EM (spec 06b 9.5)
TABLE_KEYS = ["em", "aic_text", "em_grounded", "em_outside", "f1", "unknown", "aic", "aip",
              "seed_recall", "wrong_seed", "chain_recall", "passage_recall", "chunk_recall",
              "plan_type_ok"]  # fmt: skip
SG_PAIR_METRICS = ["em", "f1", "aic", "aip", "seed_recall", "chain_recall"]
AGE_GROUP = "age_compare"  # questions with older/oldest/elder/eldest/younger/youngest
LABELS = {"pathrag": "PathRAG", "sg_node": "SG-node", "sg_triple": "SG-triple"}
ROLES = {"pathrag": "baseline", "sg_node": "control", "sg_triple": "proposed"}
# (a, b, metrics, role) in report order: primary, analysis, secondary (spec 08 section 4)
PAIRS = [
    ("pathrag", "sg_triple", ["em", "f1"], "primary"),
    ("sg_node", "sg_triple", SG_PAIR_METRICS, "analysis"),
    ("pathrag", "sg_node", ["em", "f1"], "secondary"),
]
# Seed selection analysis table (spec 08 3.2, item 2; spec 04b section 8)
SEED_KEYS = ["em", "f1", "aic", "aip", "seed_recall", "chain_recall"]
SEED_EXTRA = ["no_seed_entity_rate", "wrong_seed", "wrong_seed_1_seed", "wrong_seed_2_seed"]
TRIPLE_ONLY = ["two_seeds_rate", "fallback_rate", "scored_seeds", "close_multi_seed",
               "close_multi_seed_em"]  # fmt: skip


class CompareRefused(Exception):
    pass


def heading(name: str) -> str:
    """Column title with the role, e.g. "SG-triple (proposed)"."""
    return f"{LABELS[name]} ({ROLES[name]})"


def _run_config(run: Path) -> dict[str, Any]:
    return json.loads((run / "run_config.json").read_text(encoding="utf-8"))


# run_config.json of ``run_pathrag_A.py`` (original PathRAG run by the user, D-M20-6): flat keys
A_PATHRAG_SYSTEM = "A_pathrag_original"


def _variant(config: dict[str, Any]) -> str:
    if config.get("system") == A_PATHRAG_SYSTEM:
        return "pathrag"
    return str(config.get("variant") or (config.get("config") or {}).get("run", {}).get("variant"))


def _shared(config: dict[str, Any]) -> tuple[Any, Any, Any]:
    """(llm.model, llm.num_ctx, embedding.revision) of a SciGraph or a PathRAG run."""
    if config.get("system") == A_PATHRAG_SYSTEM:
        return config.get("llm"), config.get("num_ctx"), config.get("embedding_revision")
    c = config.get("config") or {}
    return (
        (c.get("llm") or {}).get("model"),
        (c.get("llm") or {}).get("num_ctx"),
        (c.get("embedding") or {}).get("revision"),
    )


def _without_variant(config: dict[str, Any]) -> dict[str, Any]:
    c = copy.deepcopy(config.get("config") or {})
    c.get("run", {}).pop("variant", None)
    c.get("run", {}).pop("run_id", None)
    return c


def check_runs(configs: dict[str, dict[str, Any]], rows: dict[str, list[dict[str, Any]]]) -> None:
    ids = {name: [r["question_id"] for r in sorted(rs, key=lambda r: r["question_id"])]
           for name, rs in rows.items()}  # fmt: skip
    first = next(iter(ids.values()))
    for name, value in ids.items():
        if value != first:
            raise CompareRefused(f"{name} có danh sách question_id khác các run còn lại")
    shared = {name: _shared(c) for name, c in configs.items()}
    if len(set(shared.values())) > 1:
        raise CompareRefused(f"llm.model / llm.num_ctx / embedding.revision khác nhau: {shared}")
    both = "sg_node" in configs and "sg_triple" in configs
    if both and _without_variant(configs["sg_node"]) != _without_variant(configs["sg_triple"]):
        raise CompareRefused("run_config của SG-node và SG-triple khác nhau ngoài run.variant")


def _pairs(present: list[str]) -> list[tuple[str, str, list[str], str]]:
    return [p for p in PAIRS if p[0] in present and p[1] in present]


def pair_tests(rows: dict[str, list[dict[str, Any]]], present: list[str]) -> list[dict[str, Any]]:
    by_id = {name: {r["question_id"]: r for r in rs} for name, rs in rows.items()}
    order = sorted(next(iter(by_id.values())))
    tests: list[dict[str, Any]] = []
    for a, b, metrics, role in _pairs(present):
        for metric in metrics:
            xs = [by_id[a][q].get(metric) for q in order]
            ys = [by_id[b][q].get(metric) for q in order]
            if metric == "em":
                result = mcnemar([int(x or 0) for x in xs], [int(y or 0) for y in ys])
            else:
                result = paired_bootstrap(xs, ys)
            tests.append(
                {"pair": f"{LABELS[a]} → {LABELS[b]}", "role": role, "metric": metric, **result}
            )
    by_metric: dict[str, dict[str, float | None]] = defaultdict(dict)
    for i, t in enumerate(tests):
        by_metric[t["metric"]][str(i)] = t["p"]
    for ps in by_metric.values():
        adjusted = holm(ps)
        for key, value in adjusted.items():
            tests[int(key)]["p_holm"] = value
    return tests


def seed_table(
    reports: dict[str, dict[str, Any]], present: list[str]
) -> dict[str, dict[str, Any]] | None:
    """SG-node → SG-triple seed selection analysis over all questions (None without both)."""
    if "sg_node" not in present or "sg_triple" not in present:
        return None
    table: dict[str, dict[str, Any]] = {}
    for name in ("sg_node", "sg_triple"):
        overall = reports[name]["overall"]
        seeds = overall.get("seeds") or {}
        n = overall["questions"]
        row: dict[str, Any] = {k: overall.get(k) for k in SEED_KEYS}
        row["no_seed_entity_rate"] = (
            round(seeds.get("no_seed_entity", 0) / n, 4) if n and seeds else None
        )
        for key in SEED_EXTRA[1:] + TRIPLE_ONLY:
            row[key] = seeds.get(key)
        table[name] = row
    return table


def _in_group(row: dict[str, Any], group: str) -> bool:
    if group == "all":
        return True
    if group == AGE_GROUP:
        return bool(row.get("age_compare"))
    return str(row["question_type"]) == group


def compare_runs(runs: list[Path], gold: Path, *, out: str | None = None) -> dict[str, Any]:
    configs: dict[str, dict[str, Any]] = {}
    paths: dict[str, Path] = {}
    for run in runs:
        config = _run_config(Path(run))
        name = _variant(config)
        if name not in LABELS:
            raise CompareRefused(f"{run}: variant {name!r} không thuộc pathrag/sg_node/sg_triple")
        if name in configs:
            raise CompareRefused(f"hai run cùng variant {name}")
        configs[name], paths[name] = config, Path(run)
    reports = {name: evaluate_run(paths[name], gold) for name in configs}
    rows = {name: rep["rows"] for name, rep in reports.items()}
    check_runs(configs, rows)
    present = [n for n in LABELS if n in configs]
    tests = pair_tests(rows, present)
    types = sorted({str(r["question_type"]) for rs in rows.values() for r in rs})
    table: dict[str, dict[str, dict[str, float | None]]] = {}
    groups: list[str] = ["all", *types]
    if any(r.get("age_compare") is not None for rs in rows.values() for r in rs):
        groups.append(AGE_GROUP)  # spec 08 (M27): older/younger questions, D-M27-3
    for qtype in groups:
        table[qtype] = {}
        for name in present:
            group = [r for r in rows[name] if _in_group(r, qtype)]
            table[qtype][name] = {k: _mean(group, k) for k in TABLE_KEYS}
            table[qtype][name]["n"] = len(group)
    out_dir = Path(out) if out else paths[present[0]] / "compare"
    payload = {
        "runs": {name: str(paths[name]) for name in present},
        "roles": {name: ROLES[name] for name in present},
        "table": table,
        "tests": tests,
        "seed_analysis": seed_table(reports, present),
        "failure_codes": {n: reports[n]["overall"]["failure_codes"] for n in present},
        "cost": {n: reports[n]["overall"]["cost"] for n in present},
        "index_cost": {n: reports[n]["overall"].get("index_cost") for n in present},
        "seeds": {n: reports[n]["overall"].get("seeds") for n in present},
    }
    write_json_atomic(out_dir / "compare.json", payload, pretty=True)
    write_text_atomic(out_dir / "report.md", _markdown(payload, present))
    return {"out": str(out_dir), "questions": table["all"][present[0]]["n"], "tests": len(tests)}


def _test_table(tests: list[dict[str, Any]]) -> list[str]:
    lines = ["| role | pair | metric | test | diff (b − a) | 95% CI | p | p Holm (3 pairs) |"]
    lines.append("|---|---|---|---|---|---|---|---|")
    for t in tests:
        ci = t.get("ci95")
        ci_text = f"[{ci[0]:.3f}, {ci[1]:.3f}]" if ci else "–"
        test = t.get("method") or t["test"]
        lines.append(
            f"| {t['role']} | {t['pair']} | {t['metric']} | {test} | {_fmt(t.get('diff'))} | "
            f"{ci_text} | {_fmt(t.get('p'))} | {_fmt(t.get('p_holm'))} |"
        )
    return lines


def _diff(a: Any, b: Any) -> float | None:
    numbers = (int, float)
    if isinstance(a, numbers) and isinstance(b, numbers):
        return round(float(b) - float(a), 4)
    return None


def _markdown(payload: dict[str, Any], present: list[str]) -> str:
    heads = [heading(n) for n in present]
    lines = ["# PathRAG / SG-node / SG-triple", ""]
    lines += [
        "Roles: PathRAG is the outside baseline, SG-node the control (Q4 by node), SG-triple the "
        "proposed method (Q4 by triple). PathRAG differs from SciGraph in the KG, the retrieval "
        "and the answer prompt at once: that comparison is end to end and does not separate the "
        "share of each part.",
        "",
        "## Main table",
        "",
    ]
    for qtype, cells in payload["table"].items():
        n = cells[present[0]]["n"]
        title = f"{qtype} (older/younger questions)" if qtype == AGE_GROUP else qtype
        lines += [f"### {title} (n = {n})", "", "| metric | " + " | ".join(heads) + " |"]
        lines.append("|---|" + "---|" * len(heads))
        for key in TABLE_KEYS:
            lines.append(f"| {key} | " + " | ".join(_fmt(cells[n_][key]) for n_ in present) + " |")
        lines.append("")
    main_tests = [t for t in payload["tests"] if t["role"] in ("primary", "secondary")]
    if main_tests:
        lines += ["### Paired tests: primary and secondary pairs", ""]
        lines += _test_table(main_tests) + [""]
    seeds = payload.get("seed_analysis")
    if seeds:
        lines += ["## Seed selection analysis: SG-node → SG-triple", ""]
        lines.append(f"| metric | {heading('sg_node')} | {heading('sg_triple')} | diff |")
        lines.append("|---|---|---|---|")
        for key in SEED_KEYS + SEED_EXTRA + TRIPLE_ONLY:
            a, b = seeds["sg_node"].get(key), seeds["sg_triple"].get(key)
            lines.append(f"| {key} | {_fmt(a)} | {_fmt(b)} | {_fmt(_diff(a, b))} |")
        lines.append("")
        analysis = [t for t in payload["tests"] if t["role"] == "analysis"]
        lines += ["### Paired tests: analysis pair", ""] + _test_table(analysis) + [""]
    lines += ["## Failure codes", ""]
    for name in present:
        lines.append(f"- {heading(name)}: {payload['failure_codes'][name]}")
    lines += ["", "## Cost per question (mean / median / p95)", ""]
    for name in present:
        cost = payload["cost"][name]
        parts = [f"{k} {cost[k]['mean']} / {cost[k]['median']} / {cost[k]['p95']}"
                 for k in ("llm_calls", "prompt_tokens", "output_tokens", "seconds")]  # fmt: skip
        lines.append(f"- {heading(name)}: " + "; ".join(parts))
        if payload["index_cost"].get(name):
            lines.append(f"  - index build: {payload['index_cost'][name]}")
    for name in present:
        if payload["seeds"].get(name):
            lines += ["", f"## Seeds {heading(name)}", ""]
            lines += [f"- {k}: {_fmt(v)}" for k, v in payload["seeds"][name].items()]
    return "\n".join(lines) + "\n"
