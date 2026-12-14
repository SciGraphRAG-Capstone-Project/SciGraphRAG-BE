"""Bounded paper-only context for Project chat, without graph retrieval."""

import logging
import re
from typing import Protocol

from scigraphrag.pipeline.source.artifact import JsonObject, JsonValue

LOGGER = logging.getLogger(__name__)
_WORDS = re.compile(r"\w+", re.UNICODE)
_STOP_WORDS = frozenset(
    {
        "about",
        "and",
        "are",
        "does",
        "from",
        "have",
        "paper",
        "papers",
        "that",
        "the",
        "this",
        "what",
        "which",
        "with",
    }
)
_MAX_EXCERPTS = 12
_MAX_PER_PAPER = 3
_MAX_EXCERPT_CHARS = 1200
_SUMMARY_MARKERS = ("summar", "overview", "tóm tắt", "tổng quan", "giới thiệu", "nội dung")


class VerifiedArtifactReader(Protocol):
    def get_json_verified(self, key: str, expected_sha256: str) -> JsonObject: ...


def prepare_project_papers(
    context: JsonObject, question: str, artifacts: VerifiedArtifactReader | None
) -> tuple[JsonObject, list[JsonObject]]:
    """Expose every linked Paper's metadata and select only relevant verified chunks."""
    raw_papers = context.get("papers", [])
    papers = (
        [paper for paper in raw_papers if isinstance(paper, dict)]
        if isinstance(raw_papers, list)
        else []
    )
    public_papers: list[JsonValue] = []
    for paper in papers:
        public_papers.append(
            {
                key: value
                for key, value in paper.items()
                if key not in {"chunkArtifactKey", "chunkArtifactSha256"}
            }
        )
    public_context: JsonObject = {**context, "papers": public_papers}
    if artifacts is None:
        return public_context, []

    terms = _terms(question)
    scored: list[tuple[int, int, int, JsonObject]] = []
    introductions: list[tuple[int, int, int, JsonObject]] = []
    for paper_index, paper in enumerate(papers):
        key = paper.get("chunkArtifactKey")
        digest = paper.get("chunkArtifactSha256")
        if not isinstance(key, str) or not isinstance(digest, str):
            continue
        try:
            artifact = artifacts.get_json_verified(key, digest)
        except Exception:
            LOGGER.warning("Processed paper artifact unavailable for Project chat", exc_info=True)
            continue
        chunks = artifact.get("chunks", [])
        if not isinstance(chunks, list):
            continue
        title_terms = _terms(str(paper.get("title", "")))
        title_score = len(terms & title_terms)
        for chunk_index, chunk in enumerate(chunks):
            if not isinstance(chunk, dict) or not isinstance(chunk.get("text"), str):
                continue
            text = str(chunk["text"])
            score = len(terms & _terms(text)) + title_score
            pages = chunk.get("pageNumbers", [])
            sections = chunk.get("sectionPath", [])
            candidate = (
                score,
                paper_index,
                chunk_index,
                {
                    "paperId": paper.get("paperId"),
                    "title": paper.get("title"),
                    "page": pages[0] if isinstance(pages, list) and pages else None,
                    "section": " / ".join(str(value) for value in sections)
                    if isinstance(sections, list)
                    else None,
                    "text": text[:_MAX_EXCERPT_CHARS],
                },
            )
            if score > 0:
                scored.append(candidate)
            elif chunk_index == 0:
                introductions.append(candidate)
    if not scored:
        # Cross-language questions often have no exact token overlap with the papers.
        # Offer introductory passages to the model; it must still decline unsupported claims.
        scored = introductions
    scored.sort(key=lambda item: (-item[0], item[1], item[2]))
    selected: list[JsonObject] = []
    paper_counts: dict[str, int] = {}
    for _, _, _, excerpt in scored:
        paper_id = str(excerpt["paperId"])
        if paper_counts.get(paper_id, 0) >= _MAX_PER_PAPER:
            continue
        selected.append(excerpt)
        paper_counts[paper_id] = paper_counts.get(paper_id, 0) + 1
        if len(selected) >= _MAX_EXCERPTS:
            break
    return public_context, selected


def _terms(value: str) -> set[str]:
    return {
        word.casefold()
        for word in _WORDS.findall(value)
        if len(word) > 2 and word.casefold() not in _STOP_WORDS
    }
