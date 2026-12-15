"""Name keys of the Online flow (spec 03 Q3.1): the Offline ``name_key`` (K6.1) and a word-bounded
substring test on it. ``name_key`` only removes case differences (and control characters, outer
quotes): accents and punctuation are kept, exactly as the KG merge key and PathRAG do."""

from __future__ import annotations

import re

from scigraph.text.normalize import name_key, normalize_value

__all__ = ["contains_key", "name_key", "normalize_value"]


def contains_key(text: str, x: str) -> bool:
    """True when ``name_key(x)`` occurs in ``name_key(text)`` between word boundaries."""
    k = name_key(x)
    if not k:
        return False
    return re.search(r"(?<!\w)" + re.escape(k) + r"(?!\w)", name_key(text)) is not None
