"""Spec 09 F3: SYNONYM_OF edges that Q4.3 (synonym start paths) and Q6.4 (candidates through a
synonym) do not walk. The score of a path with a synonym is unchanged (no penalty).

An edge is skipped on the first of these conditions (the order of the spec table, also the trace
bucket): ``weight < traverse.synonym_min_weight``; one of the two canonical names has no letter
(digits, punctuation and currency signs only); both names hold numbers and the number sets differ.
"""

from __future__ import annotations

import re
from typing import Any

REASONS = ("low_weight", "value_like", "number_mismatch")

_DIGITS = re.compile(r"[0-9]+")
_ROMAN = re.compile(r"^(?=[MDCLXVI])M{0,3}(CM|CD|D?C{0,3})(XC|XL|L?X{0,3})(IX|IV|V?I{0,3})$")
_ROMAN_VALUE = {"I": 1, "V": 5, "X": 10, "L": 50, "C": 100, "D": 500, "M": 1000}


def roman_to_int(token: str) -> int:
    total = 0
    for i, ch in enumerate(token):
        value = _ROMAN_VALUE[ch]
        nxt = _ROMAN_VALUE[token[i + 1]] if i + 1 < len(token) else 0
        total += -value if value < nxt else value
    return total


def _strip_punct(token: str) -> str:
    start, end = 0, len(token)
    while start < end and not token[start].isalnum():
        start += 1
    while end > start and not token[end - 1].isalnum():
        end -= 1
    return token[start:end]


def numbers(name: str) -> frozenset[int]:
    """Digit runs, and Roman numeral tokens (surrounding punctuation removed): tokens of 2+
    characters, or a single "I" / "V" / "X" right after a token that starts with a capital letter
    ("George I"). Roman numerals become integers."""
    found = {int(d) for d in _DIGITS.findall(name)}
    tokens = [_strip_punct(t) for t in name.split()]
    for i, token in enumerate(tokens):
        if not token or not _ROMAN.match(token):
            continue
        after_capital = i > 0 and tokens[i - 1][:1].isupper()
        if len(token) >= 2 or (token in {"I", "V", "X"} and after_capital):
            found.add(roman_to_int(token))
    return frozenset(found)


def value_like(name: str) -> bool:
    """No letter once digits, punctuation and currency signs are removed."""
    return not any(ch.isalpha() for ch in name)


def skip_reason(name_a: str, name_b: str, weight: float, min_weight: float) -> str | None:
    if weight < min_weight:
        return "low_weight"
    if value_like(name_a) or value_like(name_b):
        return "value_like"
    num_a, num_b = numbers(name_a), numbers(name_b)
    if num_a and num_b and num_a != num_b:
        return "number_mismatch"
    return None


class SynonymFilter:
    """Shared by Q4.3 and Q6.4 of one run. ``skipped`` holds the edges skipped for the current
    question (``reset`` once per question): each edge is counted once, under its first reason."""

    def __init__(self, min_weight: float) -> None:
        self.min_weight = min_weight
        self._reason: dict[str, str | None] = {}
        self.skipped: dict[str, str] = {}

    def reset(self) -> None:
        self.skipped = {}

    def edges(self, kg: Any, entity_id: str) -> list[tuple[str, float, str]]:
        """``kg.syn[entity_id]`` without the skipped edges, in the same order."""
        kept = []
        for other, weight, sid in kg.syn.get(entity_id, ()):
            if sid not in self._reason:
                info = kg.synonym[sid]
                self._reason[sid] = skip_reason(
                    kg.name(info.entity_a), kg.name(info.entity_b), weight, self.min_weight
                )
            reason = self._reason[sid]
            if reason is None:
                kept.append((other, weight, sid))
            else:
                self.skipped.setdefault(sid, reason)
        return kept

    def counts(self) -> dict[str, int]:
        return {r: sum(1 for v in self.skipped.values() if v == r) for r in REASONS}
