"""`scigraph error-sample` (spec 08 section 6): wrong answers sampled for manual labelling.

SG-triple (the proposed method) is the main error analysis; SG-node (the control) is sampled the
same way only to compare label distributions (spec 08 section 6, roles of 26/11/2026). Both: 50
questions with EM = 0, stratified by question_type, seed 42, with the label columns of the spec.
PathRAG: the same sampling with only generation / retrieval / other. ``other`` (the other SG run)
adds a table of the questions whose EM differs between SG-node and SG-triple, with both seeds and
whether SG-triple wins or loses.
"""

from __future__ import annotations

import json
import random
from collections import defaultdict
from pathlib import Path
from typing import Any

from scigraph.eval.metrics import seeds_of
from scigraph.eval.report import _csv, load_gold, load_run_kg, run_rows
from scigraph.eval.split import allocate
from scigraph.online.trace import safe_name

LABELS = ["decomposition", "wrong_plan_type", "compound_split", "seed", "seed_extra",
          "edge_rejected", "direction", "kg_missing", "chunk_budget", "generation",
          "passage_distractor", "other"]  # fmt: skip
PATHRAG_LABELS = ["generation", "retrieval", "other"]
BASE = ["question_id", "question", "gold", "pred", "plan_type", "failure_code", "aic", "aip",
        "trace"]  # fmt: skip
DIFF_COLUMNS = ["question_id", "question_type", "question", "gold", "sg_triple", "em_sg_node",
                "em_sg_triple", "pred_sg_node", "pred_sg_triple", "seeds_sg_node",
                "seeds_sg_triple"]  # fmt: skip
ROLES = {
    "sg_triple": "main error analysis (SG-triple, proposed method)",
    "sg_node": "comparison of label distributions only (SG-node, control)",
    "pathrag": "baseline (PathRAG): generation / retrieval / other",
}


def _config(run_dir: Path) -> dict[str, Any]:
    return json.loads((Path(run_dir) / "run_config.json").read_text(encoding="utf-8"))


def run_variant(run_dir: Path) -> str | None:
    config = _config(run_dir)
    return config.get("variant") or (config.get("config") or {}).get("run", {}).get("variant")


def _questions(run_dir: Path) -> dict[str, str]:
    config = _config(run_dir)
    data = config.get("config", {}).get("data", {})
    path = data.get("questions")
    if not path or not Path(path).is_file():
        return {}
    out = {}
    for line in Path(path).read_text(encoding="utf-8").splitlines():
        if line.strip():
            row = json.loads(line)
            out[str(row.get("question_id") or row.get("record_id"))] = row["question"]
    return out


def _trace(run_dir: Path, qid: str) -> dict[str, Any]:
    path = run_dir / "traces" / f"{safe_name(qid)}.json"
    return json.loads(path.read_text(encoding="utf-8")) if path.is_file() else {}


def error_sample(
    run_dir: Path, gold_path: Path, *, n: int = 50, seed: int = 42, other: str | None = None
) -> dict[str, Any]:
    run_dir = Path(run_dir)
    gold = load_gold(gold_path)
    questions = _questions(run_dir)
    rows = run_rows(run_dir, gold, load_run_kg(run_dir))
    pathrag = any(r.get("variant") == "pathrag" for r in rows)
    wrong = sorted((r for r in rows if r["em"] == 0), key=lambda r: r["question_id"])
    groups: dict[str, list[dict[str, Any]]] = defaultdict(list)
    for r in wrong:
        groups[str(r["question_type"])].append(r)
    share = allocate({g: len(v) for g, v in groups.items()}, n)
    rng = random.Random(seed)
    picked = []
    for g in sorted(groups):
        picked += rng.sample(groups[g], share[g])
    out = []
    for r in sorted(picked, key=lambda r: (str(r["question_type"]), r["question_id"])):
        out.append({
            **r,
            "question": questions.get(r["question_id"], ""),
            "trace": str(run_dir / "traces" / f"{safe_name(r['question_id'])}.json"),
        })  # fmt: skip
    path = run_dir / "eval" / "error_sample.csv"
    path.parent.mkdir(parents=True, exist_ok=True)
    columns = BASE + (PATHRAG_LABELS if pathrag else LABELS)
    path.write_text(_csv(columns, out), encoding="utf-8")
    variant = "pathrag" if pathrag else run_variant(run_dir)
    result: dict[str, Any] = {
        "variant": variant,
        "role": ROLES.get(str(variant)),
        "path": str(path),
        "wrong": len(wrong),
        "sampled": len(out),
        "by_type": share,
    }
    if other:
        result["diff"] = em_diff_table(run_dir, Path(other), gold, questions)
    return result


def em_diff_table(
    run_a: Path, run_b: Path, gold: dict[str, dict[str, Any]], questions: dict[str, str]
) -> dict[str, Any]:
    """Questions whose EM differs between the SG-node and the SG-triple run (either order), with
    both seeds; ``sg_triple`` is "wins" or "loses". Rows: wins first, then losses, by question_id.
    Written to ``<run_a>/eval/em_diff_vs_<run_b>.csv``."""
    runs = {run_variant(run_a): Path(run_a), run_variant(run_b): Path(run_b)}
    if set(runs) != {"sg_node", "sg_triple"}:
        raise ValueError("--compare-with needs one sg_node run and one sg_triple run")
    node, triple = runs["sg_node"], runs["sg_triple"]
    rows_n = {r["question_id"]: r for r in run_rows(node, gold, load_run_kg(node))}
    rows_t = {r["question_id"]: r for r in run_rows(triple, gold, load_run_kg(triple))}
    diff = []
    for qid in sorted(set(rows_n) & set(rows_t)):
        n, t = rows_n[qid], rows_t[qid]
        if n["em"] == t["em"]:
            continue
        diff.append({
            "question_id": qid,
            "question_type": n["question_type"],
            "question": questions.get(qid, ""),
            "gold": n["gold"],
            "sg_triple": "wins" if t["em"] > n["em"] else "loses",
            "em_sg_node": n["em"],
            "em_sg_triple": t["em"],
            "pred_sg_node": n["pred"],
            "pred_sg_triple": t["pred"],
            "seeds_sg_node": " | ".join(seeds_of(_trace(node, qid))),
            "seeds_sg_triple": " | ".join(seeds_of(_trace(triple, qid))),
        })  # fmt: skip
    diff.sort(key=lambda r: (r["sg_triple"] != "wins", r["question_id"]))
    path = Path(run_a) / "eval" / f"em_diff_vs_{Path(run_b).name}.csv"
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(_csv(DIFF_COLUMNS, diff), encoding="utf-8")
    wins = sum(1 for r in diff if r["sg_triple"] == "wins")
    return {
        "path": str(path),
        "questions": len(diff),
        "sg_triple_wins": wins,
        "sg_triple_loses": len(diff) - wins,
    }
