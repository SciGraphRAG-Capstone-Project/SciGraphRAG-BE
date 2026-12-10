"""Text normalization (K1), value patterns (K3) and the K5.1 keys: clean_str, name_key,
normalize_value.

``normalize_source_text`` is ported from TuanHV ``ingestion/parser.py::reference_from_text``.
``clean_str`` is copied from PathRAG ``PathRAG/utils.py`` (commit 32567bfc) and ``name_key``
follows PathRAG ``operate.py``: ``entity_name = clean_str(record_attributes[1].upper())``.
"""

from __future__ import annotations

import html
import re
import unicodedata
from datetime import datetime

from dateutil import parser as date_parser

MONTHS = "January|February|March|April|May|June|July|August|September|October|November|December"
FULL_DATE_PATTERNS: tuple[re.Pattern[str], ...] = (
    re.compile(rf"\b\d{{1,2}} (?:{MONTHS}) \d{{4}}\b"),
    re.compile(rf"\b(?:{MONTHS}) \d{{1,2}}, \d{{4}}\b"),
    re.compile(r"\b\d{4}-\d{2}-\d{2}\b"),
)
MONTH_YEAR_PATTERN = re.compile(rf"\b(?:{MONTHS}) \d{{4}}\b")
YEAR_PATTERN = re.compile(r"\b(?:1[0-9]{3}|20[0-9]{2})\b")
NUMBER_PATTERN = re.compile(r"^\d[\d,\.]*( \w+)?$")


def normalize_source_text(text: str) -> str:
    """K1 step 2: NFC, CRLF/CR to LF, strip only the outer whitespace."""
    text = unicodedata.normalize("NFC", text)
    text = text.replace("\r\n", "\n").replace("\r", "\n")
    return text.strip()


def normalize_title(title: str) -> str:
    return unicodedata.normalize("NFC", title).strip()


def collapse_spaces(value: str) -> str:
    return re.sub(r"\s+", " ", value).strip()


def clean_str(value: str) -> str:
    """PathRAG / LightRAG ``clean_str``: strip, unescape HTML, drop control characters."""
    result = html.unescape(value.strip())
    return re.sub(r"[\x00-\x1f\x7f-\x9f]", "", result)


def name_key(value: str) -> str:
    """K5.1 merge key: upper case only; accents, punctuation and inner spaces are kept.

    Upper-cased before ``clean_str`` exactly as PathRAG does (docs/DECISIONS.md D-K6-1)."""
    return clean_str(value.upper()).strip('"').strip("'")


def is_full_date(value: str) -> bool:
    return any(p.fullmatch(value) for p in FULL_DATE_PATTERNS)


def is_value_surface(surface: str) -> bool:
    """K3 step 6: the whole surface is a date, a month-year, a year or a number."""
    s = surface.strip()
    return bool(
        is_full_date(s)
        or MONTH_YEAR_PATTERN.fullmatch(s)
        or YEAR_PATTERN.fullmatch(s)
        or NUMBER_PATTERN.fullmatch(s)
    )


_DEFAULT_DATE = datetime(1900, 1, 1)


def normalize_value(surface: str) -> str:
    """K5.1: dates to ISO, month-year to YYYY-MM, year kept, numbers without thousands commas;
    anything else -> name_key."""
    s = surface.strip()
    try:
        if is_full_date(s):
            parsed = date_parser.parse(s, dayfirst=False, default=_DEFAULT_DATE)
            return parsed.strftime("%Y-%m-%d")
        if MONTH_YEAR_PATTERN.fullmatch(s):
            parsed = date_parser.parse(s, dayfirst=False, default=_DEFAULT_DATE)
            return parsed.strftime("%Y-%m")
    except (ValueError, OverflowError):
        return name_key(s)
    if YEAR_PATTERN.fullmatch(s):
        return s
    number = re.fullmatch(r"(\d[\d,\.]*)(?: (\w+))?", s)
    if number:
        digits = number.group(1).replace(",", "").rstrip(".")
        unit = number.group(2)
        return digits + (" " + unit if unit else "")
    return name_key(s)
