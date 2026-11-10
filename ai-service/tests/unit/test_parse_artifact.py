from pathlib import Path
from uuid import UUID

import pytest

from scigraphrag.pipeline.source.artifact import (
    CanonicalParseArtifact,
    ParseLimits,
    ParseLineage,
    PdfParseRequest,
    RawParsedElement,
    ScannedOnlyPdfError,
    build_canonical_artifact,
    build_parser_manifest,
)

_PROJECT_ID = UUID("00000000-0000-0000-0000-000000000001")
_PAPER_ID = UUID("00000000-0000-0000-0000-000000000002")
_SOURCE_ID = UUID("00000000-0000-0000-0000-000000000003")
_RUN_ID = UUID("00000000-0000-0000-0000-000000000004")
_JOB_ID = UUID("00000000-0000-0000-0000-000000000005")
_CORRELATION_ID = UUID("00000000-0000-0000-0000-000000000006")


@pytest.mark.unit
def test_builds_deterministic_offsets_hashes_table_and_formula() -> None:
    request = _request()
    manifest = build_parser_manifest(
        parser="docling-standard-pdf",
        packages={"docling": "2.148.0"},
        configuration={"doOcr": False, "tableMode": "accurate"},
    )
    raw = [
        RawParsedElement("text", "Introduction", (1,), "#/texts/0"),
        RawParsedElement(
            "table",
            "| Method | Score |\n|---|---|\n| GraphRAG | 0.91 |",
            (1,),
            "#/tables/0",
        ),
        RawParsedElement("formula", "E = mc^2", (1,), "#/texts/1"),
    ]

    def build_fixture() -> CanonicalParseArtifact:
        return build_canonical_artifact(
            request=request,
            source_sha256="a" * 64,
            docling_document={"name": "synthetic", "tables": [], "texts": []},
            raw_elements=raw,
            parser_manifest=manifest,
            conversion_status="success",
            issues=(),
        )

    first = build_fixture()
    second = build_fixture()

    assert first.artifact_sha256 == second.artifact_sha256
    assert (
        first.reference_text[first.elements[1].start_offset : first.elements[1].end_offset]
        == raw[1].text
    )
    assert (
        first.reference_text[first.elements[2].start_offset : first.elements[2].end_offset]
        == "E = mc^2"
    )
    assert [element.label for element in first.elements] == ["text", "table", "formula"]
    assert all(len(element.sha256) == 64 for element in first.elements)
    assert first.to_json()["lineage"] == request.lineage.to_json()


@pytest.mark.unit
def test_rejects_artifact_without_machine_readable_text() -> None:
    with pytest.raises(ScannedOnlyPdfError, match="OCR-disabled"):
        build_canonical_artifact(
            request=_request(),
            source_sha256="a" * 64,
            docling_document={"name": "image-only"},
            raw_elements=[],
            parser_manifest=build_parser_manifest(
                parser="docling-standard-pdf",
                packages={},
                configuration={"doOcr": False},
            ),
            conversion_status="success",
            issues=(),
        )


@pytest.mark.unit
@pytest.mark.parametrize(
    ("field", "value"),
    [("max_file_size_bytes", 0), ("max_pages", 0), ("timeout_seconds", 0)],
)
def test_rejects_non_positive_technical_bounds(field: str, value: int) -> None:
    with pytest.raises(ValueError, match=field):
        ParseLimits(
            max_file_size_bytes=value if field == "max_file_size_bytes" else 1,
            max_pages=value if field == "max_pages" else 1,
            timeout_seconds=value if field == "timeout_seconds" else 1.0,
        )


def _request() -> PdfParseRequest:
    return PdfParseRequest(
        source_path=Path("synthetic.pdf"),
        lineage=ParseLineage(
            project_id=_PROJECT_ID,
            paper_id=_PAPER_ID,
            source_id=_SOURCE_ID,
            processing_run_id=_RUN_ID,
            job_id=_JOB_ID,
            configuration_id="docling-pdf-v1",
            correlation_id=_CORRELATION_ID,
        ),
        limits=ParseLimits(
            max_file_size_bytes=1_000_000,
            max_pages=10,
            timeout_seconds=60,
        ),
    )
