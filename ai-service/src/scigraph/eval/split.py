"""`scigraph make-split` (spec 08 section 1): stratified, deterministic dev/test lists."""

from __future__ import annotations

import hashlib
import json
from collections import defaultdict
from pathlib import Path
from typing import Any

from scigraph.eval.metrics import normalize_gold


def allocate(sizes: dict[str, int], total: int) -> dict[str, int]:
    """Per-group share of ``total`` by proportion; rounding remainder goes to the largest group."""
    whole = sum(sizes.values())
    if whole == 0 or total <= 0:
        return dict.fromkeys(sizes, 0)
    total = min(total, whole)
    share = {g: min(n, round(total * n / whole)) for g, n in sizes.items()}
    largest = sorted(sizes, key=lambda g: (-sizes[g], g))
    diff = total - sum(share.values())
    i = 0
    while diff != 0 and i < 10 * len(sizes) + abs(diff) * len(sizes):
        g = largest[i % len(largest)]
        if diff > 0 and share[g] < sizes[g]:
            share[g] += 1
            diff -= 1
        elif diff < 0 and share[g] > 0:
            share[g] -= 1
            diff += 1
        i += 1
    return share


def make_split(
    question_ids: list[str], gold_rows: list[dict[str, Any]], *, dev: int, test: int, seed: int
) -> dict[str, Any]:
    gold = {g["question_id"]: g for g in map(normalize_gold, gold_rows)}
    groups: dict[str, list[str]] = defaultdict(list)
    for qid in question_ids:
        groups[str(gold.get(qid, {}).get("question_type"))].append(qid)
    for qtype in groups:
        groups[qtype].sort(key=lambda q: hashlib.sha256(f"{seed}:{q}".encode()).hexdigest())
    sizes = {g: len(v) for g, v in groups.items()}
    dev_share = allocate(sizes, dev)
    rest = {g: sizes[g] - dev_share[g] for g in sizes}
    test_share = allocate(rest, test)
    dev_ids, test_ids = [], []
    for g in sorted(groups):
        dev_ids += groups[g][: dev_share[g]]
        test_ids += groups[g][dev_share[g] : dev_share[g] + test_share[g]]
    return {
        "dev": dev_ids,
        "test": test_ids,
        "seed": seed,
        "counts_by_type": {
            g: {"all": sizes[g], "dev": dev_share[g], "test": test_share[g]} for g in sorted(groups)
        },
    }


def read_questions(path: Path) -> list[str]:
    ids = []
    for line in Path(path).read_text(encoding="utf-8").splitlines():
        if line.strip():
            row = json.loads(line)
            ids.append(str(row.get("question_id") or row.get("record_id")))
    return ids
