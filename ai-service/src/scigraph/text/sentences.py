"""K2.1 sentence splitting with exact offsets into the normalized source text."""

from __future__ import annotations

import re
from itertools import pairwise

ABBREVIATIONS = frozenset(
    {
        "Mr",
        "Mrs",
        "Ms",
        "Dr",
        "Prof",
        "St",
        "Jr",
        "Sr",
        "Mt",
        "No",
        "vs",
        "etc",
        "Inc",
        "Ltd",
        "Co",
        "Corp",
        "U.S",
        "U.K",
        "Jan",
        "Feb",
        "Mar",
        "Apr",
        "Jun",
        "Jul",
        "Aug",
        "Sep",
        "Sept",
        "Oct",
        "Nov",
        "Dec",
    }
)
_TERMINATORS = frozenset(".!?;")
_TOKEN_BEFORE = re.compile(r"([A-Za-z][A-Za-z.]*)$")


def _is_protected_period(line: str, index: int) -> bool:
    """True when the period at ``line[index]`` must not end a sentence."""
    if 0 < index < len(line) - 1 and line[index - 1].isdigit() and line[index + 1].isdigit():
        return True
    match = _TOKEN_BEFORE.search(line[max(0, index - 40) : index])
    if match is None:
        return False
    token = match.group(1)
    if len(token) == 1 and token.isupper():
        return True  # single capital initial: "I. Brandt", "J. R. R. Tolkien"
    return token in ABBREVIATIONS


def split_sentences(text: str) -> list[tuple[int, int]]:
    """Return ``(start, end)`` spans; ``text[start:end]`` has no outer whitespace."""
    spans: list[tuple[int, int]] = []
    line_start = 0
    for line in text.split("\n"):
        cuts = [0]
        for index, char in enumerate(line):
            if char not in _TERMINATORS or index + 1 >= len(line) or not line[index + 1].isspace():
                continue
            if char == "." and _is_protected_period(line, index):
                continue
            cuts.append(index + 1)
        cuts.append(len(line))
        for left, right in pairwise(cuts):
            while left < right and line[left].isspace():
                left += 1
            while right > left and line[right - 1].isspace():
                right -= 1
            if left < right:
                spans.append((line_start + left, line_start + right))
        line_start += len(line) + 1
    return spans


def byte_bounded_spans(text: str, max_bytes: int) -> list[tuple[int, int]]:
    """Split text at whitespace where possible, retaining exact source offsets."""
    if max_bytes < 4:
        raise ValueError("max_bytes must be at least 4")
    spans: list[tuple[int, int]] = []
    cursor = 0
    while cursor < len(text):
        while cursor < len(text) and text[cursor].isspace():
            cursor += 1
        if cursor == len(text):
            break
        limit = cursor
        byte_count = 0
        while limit < len(text):
            width = len(text[limit].encode("utf-8"))
            if byte_count + width > max_bytes:
                break
            byte_count += width
            limit += 1
        if limit == cursor:
            raise ValueError("max_bytes is smaller than one UTF-8 character")
        if limit < len(text):
            boundary = max(
                (index for index in range(cursor + 1, limit + 1) if text[index - 1].isspace()),
                default=0,
            )
            if boundary > cursor:
                limit = boundary
        end = limit
        while end > cursor and text[end - 1].isspace():
            end -= 1
        if end > cursor:
            spans.append((cursor, end))
        cursor = limit
    return spans
