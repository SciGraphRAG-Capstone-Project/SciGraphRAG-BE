"""Lemmatizers for predicate_key (K7). See docs/DECISIONS.md D-K7-1.

``spacy``   spaCy + en_core_web_sm in this process (the spec choice; needs compiled spaCy wheels).
           Also what the Linux container of ``claims.lemmatizer: spacy_docker`` runs (D-ENV-1).
``lookup``  spaCy's own English lookup table from ``spacy-lookups-data`` (pure Python). Fallback
           only: it has no part of speech, e.g. "as" -> "a" (D-K7-1).
"""

from __future__ import annotations

import gzip
import importlib
import json
import re
from importlib import metadata
from pathlib import Path
from typing import Protocol

from scigraph.ids import sha256_bytes

_TOKEN = re.compile(r"n't|\w+(?=n't\b)|\w+(?:['’\-.]\w+)*|[^\w\s]")
# The lookup table has no part of speech; these function-verb forms are fixed by hand.
LOOKUP_OVERRIDES = {"does": "do", "doing": "do", "done": "do", "n't": "not", "ca": "can"}


class Lemmatizer(Protocol):
    name: str
    version: str

    def lemmas(self, text: str) -> list[tuple[str, str]]: ...


class LookupLemmatizer:
    name = "lookup"

    def __init__(self) -> None:
        package = importlib.import_module("spacy_lookups_data")
        path = Path(package.__file__).parent / "data" / "en_lemma_lookup.json.gz"
        raw = gzip.decompress(path.read_bytes())
        self._table: dict[str, str] = json.loads(raw)
        self.version = (
            f"spacy-lookups-data=={metadata.version('spacy-lookups-data')}"
            f":en_lemma_lookup:{sha256_bytes(raw)[:16]}"
        )

    def lemma(self, token: str) -> str:
        lower = token.lower()
        if lower in LOOKUP_OVERRIDES:
            return LOOKUP_OVERRIDES[lower]
        value = self._table.get(lower, lower)
        # The table turns ordinals into digits ("first" -> "1"); keep the word instead (D-K7-1).
        return lower if lower.isalpha() and not value.isalpha() else value

    def lemmas(self, text: str) -> list[tuple[str, str]]:
        return [(t, self.lemma(t)) for t in _TOKEN.findall(text.lower())]


class SpacyLemmatizer:
    name = "spacy"

    def __init__(self, model: str = "en_core_web_sm") -> None:
        spacy = importlib.import_module("spacy")
        self._nlp = spacy.load(model, disable=["parser", "ner"])
        model_version = str(self._nlp.meta.get("version"))
        self.version = f"spacy=={spacy.__version__}:{model}=={model_version}"
        self.details = {
            "spacy_version": spacy.__version__,
            "spacy_model": model,
            "spacy_model_version": model_version,
        }

    def lemmas(self, text: str) -> list[tuple[str, str]]:
        return [(t.text.lower(), t.lemma_.lower()) for t in self._nlp(text) if not t.is_space]


def load_lemmatizer(name: str, spacy_model: str = "en_core_web_sm") -> Lemmatizer:
    if name == "spacy":
        return SpacyLemmatizer(spacy_model)
    if name == "lookup":
        return LookupLemmatizer()
    raise ValueError(f"unknown lemmatizer {name!r}")
