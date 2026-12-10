"""Answer normalization (spec 08 section 2): SQuAD-style, plus accent stripping."""

from __future__ import annotations

import re
import string
import unicodedata
from typing import Any

_PUNCT = set(string.punctuation) | {"–", "—", "‘", "’", "“", "”"}
_ARTICLES = re.compile(r"\b(a|an|the)\b")
# Letters that NFKD does not decompose (so "Mn" stripping keeps them): D-M20-1.
_LETTERS = str.maketrans(
    {
        "ł": "l", "Ł": "L", "ø": "o", "Ø": "O", "đ": "d", "Đ": "D", "ð": "d", "Ð": "D",
        "ß": "ss", "æ": "ae", "Æ": "AE", "œ": "oe", "Œ": "OE", "þ": "th", "Þ": "Th", "ı": "i",
    }
)  # fmt: skip


def norm(text: str | None) -> str:
    s = unicodedata.normalize("NFKD", text or "")
    s = "".join(ch for ch in s if unicodedata.category(ch) != "Mn").translate(_LETTERS)
    s = s.lower()
    s = "".join(ch for ch in s if ch not in _PUNCT)
    s = _ARTICLES.sub(" ", s)
    return " ".join(s.split())


def gold_answers(gold: dict[str, Any]) -> list[str]:
    answers = [str(gold.get("answer") or "")]
    answers += [str(a) for a in gold.get("answer_aliases") or []]
    return [a for a in answers if a]
