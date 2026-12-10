"""Accent- and punctuation-folded comparison key.

Not used by the KG build K0-K8 (spec 0.4: entities merge by ``name_key`` only) nor by the Online
flow (since 23/11/2026 it compares ``name_key``, docs/DECISIONS.md D-O23-*). Only the ``stats-kg``
estimate "entities that would share a name_key after removing accents and punctuation" (spec
9.3) uses it.
"""

from __future__ import annotations

import re
import unicodedata


def strip_accents(value: str) -> str:
    decomposed = unicodedata.normalize("NFKD", value)
    return "".join(ch for ch in decomposed if unicodedata.category(ch) != "Mn")


def fold_key(value: str) -> str:
    """NFKC + lower, accent stripping, non-alphanumerics to space, collapsed spaces."""
    s = unicodedata.normalize("NFKC", value).lower()
    s = strip_accents(s)
    s = re.sub(r"[\W_]+", " ", s)
    return re.sub(r"\s+", " ", s).strip()
