"""K1 adapter: verified Project PDF parse artifacts become SciGraph Source records.

Only the input boundary differs from the research build. K2-K8 consume the
original SciGraph model and implementation, with no synthetic benchmark labels.
"""

from __future__ import annotations

from hashlib import sha256

from scigraph import ids
from scigraph.io.datasets import DatasetLoad
from scigraph.models import Source
from scigraph.text.normalize import normalize_source_text, normalize_title
from scigraphrag.application.dto.graph_build_message import GraphBuildManifest
from scigraphrag.pipeline.source.artifact import JsonObject


def pdf_sources(
    manifest: GraphBuildManifest, parse_artifacts: tuple[JsonObject, ...]
) -> DatasetLoad:
    """Preserve parsed PDF text and Project lineage without importing question labels."""
    if len(parse_artifacts) != len(manifest.papers):
        raise ValueError("one verified parse artifact is required per manifest Paper")
    by_id: dict[str, Source] = {}
    for paper, parsed in zip(manifest.papers, parse_artifacts, strict=True):
        lineage = parsed.get("lineage")
        if not isinstance(lineage, dict) or any(
            str(lineage.get(field)) != str(value)
            for field, value in (
                ("projectId", manifest.projectId),
                ("paperId", paper.paperId),
                ("sourceId", paper.sourceId),
                ("processingRunId", paper.processing.runId),
            )
        ):
            raise ValueError("parse artifact lineage differs from the immutable build manifest")
        if parsed.get("sourceSha256") != paper.sha256:
            raise ValueError("parse artifact PDF hash differs from the immutable build manifest")
        raw_text = parsed.get("referenceText")
        if not isinstance(raw_text, str):
            raise ValueError("parse artifact has no reference text")
        text = normalize_source_text(raw_text)
        if not text:
            raise ValueError("SciGraph K1 cannot use an empty PDF source")
        elements = parsed.get("elements")
        title = ""
        if isinstance(elements, list):
            title = next(
                (
                    normalize_title(str(item.get("text", "")))
                    for item in elements
                    if isinstance(item, dict) and str(item.get("label", "")).casefold() == "title"
                ),
                "",
            )
        source_id = ids.source_id(title, text)
        existing = by_id.get(source_id)
        if existing is not None:
            by_id[source_id] = existing.model_copy(
                update={"record_ids": sorted({*existing.record_ids, str(paper.paperId)})}
            )
            continue
        by_id[source_id] = Source(
            source_id=source_id,
            dataset="pdf",
            title=title,
            text=text,
            text_sha256=sha256(text.encode("utf-8")).hexdigest(),
            record_ids=[str(paper.paperId)],
        )
    return DatasetLoad(
        sources=[by_id[key] for key in sorted(by_id)],
        questions=[],
        gold=[],
        records_read=len(manifest.papers),
    )
