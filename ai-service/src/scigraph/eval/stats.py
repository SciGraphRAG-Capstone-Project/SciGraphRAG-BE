"""Paired significance tests for `scigraph eval-compare` (spec 08 section 4).

EM: McNemar on discordant pairs (exact two-sided binomial when b + c < 25, otherwise chi-square
with continuity correction). F1, AIC, AIP, seed recall, chain recall: paired bootstrap, 1,000
resamples of the questions with replacement, seed 42, 95% interval from the 2.5 / 97.5 percentiles.
Holm correction over the three pairs, per metric.
"""

from __future__ import annotations

import math
import random
from statistics import fmean
from typing import Any

EXACT_LIMIT = 25


def _binomial_two_sided(k: int, n: int) -> float:
    """Exact two-sided binomial test with p = 0.5 (doubled smaller tail, capped at 1)."""
    if n == 0:
        return 1.0
    low = min(k, n - k)
    tail = sum(math.comb(n, i) for i in range(low + 1)) / 2**n
    return min(1.0, 2 * tail)


def _chi2_sf_1df(x: float) -> float:
    """Survival function of chi-square with one degree of freedom."""
    return math.erfc(math.sqrt(x / 2)) if x > 0 else 1.0


def mcnemar(a: list[int], b: list[int]) -> dict[str, Any]:
    """a, b: 0/1 per question, same order. b_count = a right / b wrong, c_count = the reverse."""
    if len(a) != len(b):
        raise ValueError("paired lists of different length")
    only_a = sum(1 for x, y in zip(a, b, strict=True) if x and not y)
    only_b = sum(1 for x, y in zip(a, b, strict=True) if y and not x)
    n = only_a + only_b
    if n < EXACT_LIMIT:
        p = _binomial_two_sided(only_a, n)
        method = "exact_binomial"
        statistic = None
    else:
        statistic = (abs(only_a - only_b) - 1) ** 2 / n
        p = _chi2_sf_1df(statistic)
        method = "chi2_continuity"
    return {
        "test": "mcnemar",
        "method": method,
        "b": only_a,
        "c": only_b,
        "statistic": statistic,
        "p": p,
        "mean_a": fmean(a) if a else None,
        "mean_b": fmean(b) if b else None,
        "diff": (fmean(b) - fmean(a)) if a else None,
    }


def paired_bootstrap(
    a: list[float | None], b: list[float | None], *, resamples: int = 1000, seed: int = 42
) -> dict[str, Any]:
    """Mean difference b - a over questions where both values exist, with a 95% interval."""
    pairs = [(x, y) for x, y in zip(a, b, strict=True) if x is not None and y is not None]
    if not pairs:
        return {"test": "paired_bootstrap", "n": 0, "diff": None, "ci95": None, "p": None}
    diffs = [y - x for x, y in pairs]
    rng = random.Random(seed)
    n = len(diffs)
    means = []
    for _ in range(resamples):
        means.append(fmean(diffs[rng.randrange(n)] for _ in range(n)))
    means.sort()
    low = means[int(math.floor(0.025 * (resamples - 1)))]
    high = means[int(math.ceil(0.975 * (resamples - 1)))]
    observed = fmean(diffs)
    # two-sided bootstrap p: share of resampled means on the other side of zero, doubled
    if observed >= 0:
        share = sum(1 for m in means if m <= 0) / resamples
    else:
        share = sum(1 for m in means if m >= 0) / resamples
    return {
        "test": "paired_bootstrap",
        "n": n,
        "mean_a": fmean(x for x, _ in pairs),
        "mean_b": fmean(y for _, y in pairs),
        "diff": observed,
        "ci95": [low, high],
        "p": min(1.0, 2 * share),
        "resamples": resamples,
        "seed": seed,
    }


def holm(p_values: dict[str, float | None]) -> dict[str, float | None]:
    """Holm-Bonferroni adjusted p-values (keys without a p stay None)."""
    present = sorted(((p, k) for k, p in p_values.items() if p is not None), key=lambda x: x)
    m = len(present)
    adjusted: dict[str, float | None] = dict.fromkeys(p_values)
    running = 0.0
    for i, (p, key) in enumerate(present):
        running = max(running, min(1.0, (m - i) * p))
        adjusted[key] = running
    return adjusted
