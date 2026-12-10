"""K1: read 2Wiki / HotpotQA / MuSiQue, keep only contexts, split gold off.

Ported from TuanHV ``datasets/twowiki.py::iter_examples`` (ijson streaming, leakage-safe split of
questions and labels) and extended with HotpotQA and MuSiQue.
"""

from __future__ import annotations

import json
from collections.abc import Callable, Iterator
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

import ijson

from scigraph import ids
from scigraph.models import ErrorRecord, Source
from scigraph.text.normalize import normalize_source_text, normalize_title

DATASETS = ("2wiki", "hotpotqa", "musique")
# Fields that only the evaluation may read (V12 checks that none reach K2-K8 records).
GOLD_FIELDS = frozenset(
    {
        "answer",
        "answer_id",
        "answer_aliases",
        "answerable",
        "supporting_facts",
        "evidences",
        "evidences_id",
        "entity_ids",
        "question_decomposition",
        "is_supporting",
        "question",
        # Online spec 01 section 1.2: question type and yes/no flag are gold information too.
        "question_type",
        "is_yes_no",
    }
)


@dataclass
class DatasetLoad:
    sources: list[Source]
    questions: list[dict[str, Any]]
    gold: list[dict[str, Any]]
    errors: list[ErrorRecord] = field(default_factory=list)
    records_read: int = 0
    skipped_unanswerable: int = 0  # MuSiQue records with answerable = false (Online spec 01)


def iter_records(
    path: Path,
    *,
    start_index: int = 0,
    limit: int | None = None,
    keep: Callable[[dict], bool] | None = None,
) -> Iterator[dict]:
    """Stream records from a JSON array (2Wiki, HotpotQA) or JSON Lines (MuSiQue).

    ``keep`` (data.split_file) filters records first; start_index and limit count kept ones."""
    with path.open("rb") as stream:
        head = stream.read(64).lstrip()
    is_array = head.startswith(b"[")
    yielded = 0
    with path.open("rb") as stream:
        items: Iterator[Any]
        if is_array:
            items = ijson.items(stream, "item", use_float=True)
        else:
            items = (json.loads(line) for line in stream if line.strip())
        index = -1
        for position, item in enumerate(items):
            if not isinstance(item, dict):
                raise ValueError(f"record {position} in {path} is not an object")
            if keep is not None and not keep(item):
                continue
            index += 1
            if index < start_index:
                continue
            if limit is not None and yielded >= limit:
                break
            yielded += 1
            yield item


def record_id(dataset: str, item: dict[str, Any]) -> str:
    key = "id" if dataset == "musique" else "_id"
    if key not in item:
        raise ValueError(f"{dataset} record has no {key!r} field")
    return str(item[key])


def record_paragraphs(dataset: str, item: dict[str, Any]) -> list[tuple[str, str]]:
    """(title, raw text) pairs of one record."""
    if dataset in ("2wiki", "hotpotqa"):
        return [
            (str(title), "\n".join(str(sentence) for sentence in sentences))
            for title, sentences in item["context"]
        ]
    if dataset == "musique":
        return [(str(p["title"]), str(p["paragraph_text"])) for p in item["paragraphs"]]
    raise ValueError(f"unknown dataset {dataset!r}; use one of {DATASETS}")


def question_type(dataset: str, item: dict[str, Any], rid: str) -> str | None:
    """Online spec 01 section 1.2: 2Wiki / HotpotQA ``type``; MuSiQue: the ``id`` prefix before
    ``__`` (``2hop``, ``3hop1``, ...)."""
    if dataset == "musique":
        return rid.split("__", 1)[0] if "__" in rid else None
    value = item.get("type")
    return None if value is None else str(value)


def supporting_facts(dataset: str, item: dict[str, Any]) -> list[Any]:
    if dataset == "musique":
        return [[p.get("title"), -1] for p in item.get("paragraphs", []) if p.get("is_supporting")]
    return list(item.get("supporting_facts") or [])


def record_gold(dataset: str, item: dict[str, Any], rid: str) -> dict[str, Any]:
    """Gold line: the fields of Online spec 01 section 1.2, then every other label field found."""
    answer = item.get("answer")
    answer_text = "" if answer is None else str(answer)
    gold: dict[str, Any] = {
        "question_id": rid,
        "dataset": dataset,
        "answer": answer,
        "answer_aliases": list(item.get("answer_aliases") or []),
        "question_type": question_type(dataset, item, rid),
        "supporting_facts": supporting_facts(dataset, item),
        "evidences": list(item.get("evidences") or []) if dataset == "2wiki" else [],
        "is_yes_no": answer_text.strip().lower() in {"yes", "no"},
    }
    for key in (
        "answer_id",
        "answerable",
        "evidences_id",
        "entity_ids",
        "type",
        "level",
        "question_decomposition",
    ):
        if key in item:
            gold[key] = item[key]
    if dataset == "musique":
        gold["supporting_paragraphs"] = [
            {"idx": p.get("idx"), "title": p.get("title")}
            for p in item.get("paragraphs", [])
            if p.get("is_supporting")
        ]
    return gold


def passages_sha256(sources: list[Source]) -> str:
    """Hash of the deduplicated passage set: sha256 of the sorted [title, text_sha256] pairs as
    canonical JSON. Independent of question order, so configs A, B, C can show the same input."""
    pairs = sorted([s.title, s.text_sha256] for s in sources)
    return ids.sha256_text(ids.canonical_json(pairs))


def split_ids(split_file: Path, split: str) -> list[str]:
    """Question ids of one split of a splits/*.json file (``scigraph make-split``)."""
    data = json.loads(split_file.read_text(encoding="utf-8"))
    if split not in data or not isinstance(data[split], list):
        raise ValueError(f"{split_file} has no list {split!r}")
    return [str(x) for x in data[split]]


def load_dataset(
    path: Path,
    dataset: str,
    *,
    start_index: int = 0,
    limit: int | None = None,
    only_ids: list[str] | None = None,
) -> DatasetLoad:
    builders: dict[str, dict[str, Any]] = {}
    questions: list[dict[str, Any]] = []
    gold: list[dict[str, Any]] = []
    errors: list[ErrorRecord] = []
    count = 0
    skipped = 0
    wanted = set(only_ids) if only_ids is not None else None
    keep = None if wanted is None else (lambda item: record_id(dataset, item) in wanted)
    for item in iter_records(path, start_index=start_index, limit=limit, keep=keep):
        count += 1
        rid = record_id(dataset, item)
        if dataset == "musique" and item.get("answerable") is False:
            skipped += 1  # Online spec 01: MuSiQue keeps only answerable questions
            continue
        # Online spec 01 section 1.1: no question type here (it is gold information).
        questions.append({"question_id": rid, "dataset": dataset, "question": item.get("question")})
        gold.append(record_gold(dataset, item, rid))
        for raw_title, raw_text in record_paragraphs(dataset, item):
            title = normalize_title(raw_title)
            text = normalize_source_text(raw_text)
            if not text:
                errors.append(
                    ErrorRecord(
                        stage="k1_read",
                        code="EMPTY_SOURCE",
                        level="warning",
                        message=f"empty paragraph {title!r} in record {rid}",
                    )
                )
                continue
            sid = ids.source_id(title, text)
            builder = builders.get(sid)
            if builder is None:
                builders[sid] = {
                    "source_id": sid,
                    "dataset": dataset,
                    "title": title,
                    "text": text,
                    "text_sha256": ids.sha256_text(text),
                    "record_ids": [rid],
                }
            elif rid not in builder["record_ids"]:
                builder["record_ids"].append(rid)
    if wanted is not None and start_index == 0 and limit is None:
        missing = wanted - {q["question_id"] for q in questions}
        if missing:
            example = sorted(missing)[0]
            raise ValueError(f"{len(missing)} split ids are not in {path}, e.g. {example}")
    if skipped:
        errors.append(
            ErrorRecord(
                stage="k1_read",
                code="UNANSWERABLE_SKIPPED",
                level="warning",
                message=f"{skipped} MuSiQue records with answerable=false were skipped",
            )
        )
    sources = [Source(**builders[sid]) for sid in sorted(builders)]
    return DatasetLoad(
        sources=sources,
        questions=questions,
        gold=gold,
        errors=errors,
        records_read=count,
        skipped_unanswerable=skipped,
    )
