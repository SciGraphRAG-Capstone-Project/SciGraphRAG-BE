"""Official entity normalization sequence from the scientific pipeline."""

import re
import unicodedata

_WHITESPACE = re.compile(r"\s+")


def normalize_entity_name(value: str) -> str:
    """Apply NFKC, casefold, trim, then whitespace collapse without merging identity."""
    normalized = unicodedata.normalize("NFKC", value).casefold().strip()
    return _WHITESPACE.sub(" ", normalized)
