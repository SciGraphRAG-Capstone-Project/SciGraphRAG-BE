from pathlib import Path
from uuid import UUID

import pytest
from tests.fixtures.synthetic_pdf import (
    write_formula_pdf,
    write_image_only_pdf,
    write_scientific_pdf,
)

from scigraphrag.infrastructure.paper_sources.docling_parser import DoclingPdfParser
from scigraphrag.pipeline.chunking.artifact import ChunkingConfig, build_chunk_artifact
from scigraphrag.pipeline.source.artifact import (
    ParseLimits,
    ParseLineage,
    PdfParseRequest,
    ScannedOnlyPdfError,
)


@pytest.mark.integration
@pytest.mark.slow
def test_parses_synthetic_scientific_pdf_with_canonical_integrity(tmp_path: Path) -> None:
    source = write_scientific_pdf(tmp_path / "scientific.pdf")

    artifact = DoclingPdfParser().parse(_request(source))

    assert artifact.conversion_status in {"success", "partial_success"}
    assert "Machine-readable experimental results." in artifact.reference_text
    assert any(element.label == "table" for element in artifact.elements)
    assert "E = mc^2" in artifact.reference_text
    assert len(artifact.source_sha256) == 64
    assert len(artifact.document_sha256) == 64
    assert len(artifact.artifact_sha256) == 64
    assert artifact.parser_manifest.to_json()["configuration"] == dict(
        artifact.parser_manifest.configuration
    )
    for element in artifact.elements:
        assert artifact.reference_text[element.start_offset : element.end_offset] == element.text

    chunk_artifact = build_chunk_artifact(
        artifact,
        configuration=ChunkingConfig(
            configuration_id="structure-aware-v1-test",
            max_characters=500,
        ),
        source_language="en",
    )
    assert chunk_artifact.parse_artifact_sha256 == artifact.artifact_sha256
    assert all(
        artifact.reference_text[chunk.start_offset : chunk.end_offset] == chunk.text
        for chunk in chunk_artifact.chunks
    )
    assert any(
        component.kind == "table"
        for chunk in chunk_artifact.chunks
        for component in chunk.component_refs
    )


@pytest.mark.integration
@pytest.mark.slow
def test_rejects_image_only_pdf_without_ocr_fallback(tmp_path: Path) -> None:
    source = write_image_only_pdf(tmp_path / "image-only.pdf")

    with pytest.raises(ScannedOnlyPdfError, match="OCR-disabled"):
        DoclingPdfParser().parse(_request(source))


@pytest.mark.integration
@pytest.mark.slow
def test_enriches_displayed_formula_with_canonical_latex(tmp_path: Path) -> None:
    source = write_formula_pdf(tmp_path / "formula.pdf")

    artifact = DoclingPdfParser().parse(_request(source))

    formulas = [element for element in artifact.elements if element.label == "formula"]
    assert len(formulas) == 1
    assert formulas[0].text == r"x = y + \frac { a + b } { c }"
    assert formulas[0].page_numbers == (1,)
    assert formulas[0].source_ref.startswith("#/texts/")
    assert (
        artifact.reference_text[formulas[0].start_offset : formulas[0].end_offset]
        == formulas[0].text
    )


def _request(source: Path) -> PdfParseRequest:
    return PdfParseRequest(
        source_path=source,
        lineage=ParseLineage(
            project_id=UUID("10000000-0000-0000-0000-000000000001"),
            paper_id=UUID("10000000-0000-0000-0000-000000000002"),
            source_id=UUID("10000000-0000-0000-0000-000000000003"),
            processing_run_id=UUID("10000000-0000-0000-0000-000000000004"),
            job_id=UUID("10000000-0000-0000-0000-000000000005"),
            configuration_id="docling-pdf-v1",
            correlation_id=UUID("10000000-0000-0000-0000-000000000006"),
        ),
        limits=ParseLimits(
            max_file_size_bytes=1_000_000,
            max_pages=5,
            timeout_seconds=180,
        ),
    )
