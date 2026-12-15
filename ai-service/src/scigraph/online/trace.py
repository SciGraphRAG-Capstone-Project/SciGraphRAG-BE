"""Q9: run files, atomic writes, checkpoint and resume (spec 06 Q9)."""

from __future__ import annotations

import json
import os
import re
import shutil
import statistics
from collections import Counter
from pathlib import Path
from typing import Any

from scigraph.ids import canonical_json
from scigraph.io.artifact import read_jsonl, write_json_atomic
from scigraph.online.config import OnlineStop
from scigraph.online.plan_check import q3_summary

RUN_FILES = (
    "run_config.json",
    "scope_report.json",
    "results.jsonl",
    "cost.jsonl",
    "llm_outputs.jsonl",
    "flags.jsonl",
    "summary.json",
)


def safe_name(question_id: str) -> str:
    return re.sub(r"[^A-Za-z0-9_.-]", "_", question_id)


def percentile(values: list[float], q: float) -> float:
    if not values:
        return 0.0
    ordered = sorted(values)
    position = (len(ordered) - 1) * q
    low = int(position)
    high = min(low + 1, len(ordered) - 1)
    return ordered[low] + (ordered[high] - ordered[low]) * (position - low)


def describe(values: list[float]) -> dict[str, float]:
    if not values:
        return {"mean": 0.0, "median": 0.0, "p95": 0.0, "total": 0.0}
    return {
        "mean": round(statistics.fmean(values), 4),
        "median": round(statistics.median(values), 4),
        "p95": round(percentile(values, 0.95), 4),
        "total": round(sum(values), 4),
    }


class RunWriter:
    def __init__(self, output_dir: Path, config_hash: str, *, force: bool = False) -> None:
        self.dir = Path(output_dir)
        self.config_hash = config_hash
        self.force = force
        self._appended = 0

    def prepare(self) -> set[str]:
        """Return the question_ids already done (resume); refuse a different config_hash."""
        if self.force and self.dir.exists():
            for name in RUN_FILES:
                (self.dir / name).unlink(missing_ok=True)
            shutil.rmtree(self.dir / "traces", ignore_errors=True)
        self.dir.mkdir(parents=True, exist_ok=True)
        (self.dir / "traces").mkdir(exist_ok=True)
        config_path = self.dir / "run_config.json"
        results = self.dir / "results.jsonl"
        if config_path.is_file():
            previous = json.loads(config_path.read_text(encoding="utf-8")).get("config_hash")
            if previous != self.config_hash:
                raise OnlineStop(
                    "CONFIG_HASH_MISMATCH",
                    f"{self.dir} đã có kết quả của config_hash {str(previous)[:12]} → --force",
                )
        if not results.is_file():
            return set()
        return {row["question_id"] for row in read_jsonl(results)}

    def write_json(self, name: str, value: Any) -> None:
        write_json_atomic(self.dir / name, value, pretty=True)

    def write_trace(self, question_id: str, trace: dict[str, Any]) -> None:
        write_json_atomic(
            self.dir / "traces" / f"{safe_name(question_id)}.json", trace, pretty=True
        )

    def append(self, name: str, rows: list[dict[str, Any]], *, sync: bool = True) -> None:
        if not rows:
            return
        with (self.dir / name).open("a", encoding="utf-8", newline="\n") as stream:
            for row in rows:
                stream.write(canonical_json(row) + "\n")
            stream.flush()
            if sync:
                os.fsync(stream.fileno())

    def summary(self) -> dict[str, Any]:
        results = _last_by_id(read_jsonl(self.dir / "results.jsonl"))
        costs = _last_by_id(_read(self.dir / "cost.jsonl"))
        seconds = [c["seconds"].get("total", 0.0) for c in costs.values()]
        prompt = [c["prompt_tokens"] for c in costs.values()]
        output = [c["output_tokens"] for c in costs.values()]
        calls = [c["llm_calls"] for c in costs.values()]
        flags = _last_by_id(_read(self.dir / "flags.jsonl"))
        q3 = q3_summary([f.get("q3") for f in flags.values()])
        n_chunks = [float(f.get("n_passages", f.get("n_chunks")) or 0) for f in flags.values()]
        chunk_chars = [float(c.get("chunk_chars") or 0) for c in costs.values()]
        skipped = Counter(
            r
            for f in flags.values()
            for r in f.get("passages_skipped", f.get("chunks_skipped")) or []
        )
        per_question = {
            "mean": round(statistics.fmean(n_chunks), 4) if n_chunks else 0.0,
            "max": int(max(n_chunks)) if n_chunks else 0,
        }
        chars_per_question = {
            "mean": round(statistics.fmean(chunk_chars), 1) if chunk_chars else 0.0,
            "p95": round(percentile(chunk_chars, 0.95), 1),
        }
        skipped_counts: dict[str, int] = dict(sorted(skipped.items()))
        extra: dict[str, Any] = {}
        if any("context_kind" in r for r in results.values()):  # SciGraph runs (spec 06b 6.3)
            kinds = Counter(r.get("context_kind") for r in results.values())
            skipped_counts = {reason: skipped.get(reason, 0) for reason in ("MAX_CHUNKS", "BUDGET")}
            entity = [
                sum(1 for row in r.get("passages") or [] if row.get("kind") == "entity")
                for r in results.values()
            ]  # spec 09 F7
            extra["context"] = {
                **{k: kinds.get(k, 0) for k in ("full", "partial", "seed", "none")},
                "passages_per_question": per_question,
                "passage_chars_per_question": chars_per_question,
                "passages_skipped": skipped_counts,
                "entity_passages": sum(entity),
                "entity_passages_per_question": {
                    "mean": round(statistics.fmean(entity), 4) if entity else 0.0,
                    "max": max(entity) if entity else 0,
                },
            }
        variants = {r.get("variant") for r in results.values()}
        if "sg_triple" in variants:
            extra["sg_triple"] = {
                "questions_with_2_seeds": sum(
                    1 for f in flags.values() if (f.get("n_seeds") or 0) >= 2
                ),
                "questions_with_fallback": sum(1 for f in flags.values() if f.get("fallback")),
                "close_multi_seed": sum(1 for f in flags.values() if f.get("close_multi_seed")),
                "seed_branch": {  # root steps by decision (spec 09 F4)
                    b: sum((f.get("seed_branch") or []).count(b) for f in flags.values())
                    for b in ("exact", "soft", "fallback")
                },
            }
        if any("synonym_skipped" in f for f in flags.values()):  # spec 09 F3, every question
            extra["synonym_skipped"] = {
                r: sum((f.get("synonym_skipped") or {}).get(r, 0) for f in flags.values())
                for r in ("low_weight", "value_like", "number_mismatch")
            }
        if any("q8b_used" in f for f in flags.values()):  # spec 10 (M31): runs with Q8b on
            used = [r for r in results.values() if r.get("q8b_used")]
            extra["q8b"] = {
                "triggered": len(used),
                "answered": sum(1 for r in used if r.get("q8b_answer") != "unknown"),
                "still_unknown": sum(1 for r in used if r.get("q8b_answer") == "unknown"),
                "llm_error": sum(1 for r in used if r.get("q8b_error")),
                "context_overflow": sum(1 for f in flags.values() if f.get("q8b_context_overflow")),
                "seconds": round(sum(c["seconds"].get("q8b", 0.0) for c in costs.values()), 3),
            }
        return {
            "questions": len(results),
            "failure_codes": dict(
                sorted(Counter(r["failure_code"] or "NONE" for r in results.values()).items())
            ),
            "plan_types": dict(
                sorted(Counter(r["plan_type"] or "NONE" for r in results.values()).items())
            ),
            "q3_repair_calls": q3["repair_calls"],  # kept for compatibility (= q3.repair_calls)
            "q3": q3,
            "unknown_answers": sum(1 for r in results.values() if r["qwen_answer"] == "unknown"),
            "llm_calls": describe(calls),
            "prompt_tokens": describe(prompt),
            "output_tokens": describe(output),
            "seconds": describe(seconds),
            "chunks_per_question": per_question,  # passages since spec 06b (key kept)
            "chunk_chars_per_question": chars_per_question,
            "chunks_skipped": skipped_counts,
            "context_overflow": sum(1 for f in flags.values() if f.get("context_overflow")),
            **extra,
        }


def _read(path: Path) -> list[dict[str, Any]]:
    return read_jsonl(path) if path.is_file() else []


def _last_by_id(rows: list[dict[str, Any]]) -> dict[str, dict[str, Any]]:
    by_id: dict[str, dict[str, Any]] = {}
    for row in rows:
        by_id[row["question_id"]] = row
    return by_id
