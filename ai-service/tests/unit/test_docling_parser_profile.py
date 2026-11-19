import pytest

from scigraphrag.infrastructure.paper_sources.docling_parser import DoclingPdfParser
from scigraphrag.pipeline.source.artifact import ParseLimits


@pytest.mark.unit
def test_uses_locked_ocr_table_formula_and_remote_service_profile() -> None:
    options = DoclingPdfParser.pipeline_options(timeout_seconds=30)
    limits = ParseLimits(max_file_size_bytes=1_000_000, max_pages=5, timeout_seconds=30)
    manifest = DoclingPdfParser.parser_manifest(options, limits)
    config = dict(manifest.configuration)
    packages = dict(manifest.packages)

    assert config == {
        "allowExternalPlugins": False,
        "doFormulaEnrichment": True,
        "doOcr": False,
        "doPictureClassification": False,
        "doPictureDescription": False,
        "doTableStructure": True,
        "enableRemoteServices": False,
        "generatePageImages": True,
        "generatePictureImages": True,
        "generateTableImages": True,
        "documentTimeout": 30,
        "maxFileSizeBytes": 1_000_000,
        "maxPages": 5,
        "tableMode": "accurate",
    }
    assert packages == {
        "docling": "2.148.0",
        "docling-core": "2.106.0",
        "docling-ibm-models": "4.0.4",
        "docling-parse": "7.24.2",
        "qwen-vl-utils": "0.0.14",
        "transformers": "5.22.2",
    }
    assert len(manifest.sha256) == 64


@pytest.mark.unit
def test_manifest_hash_changes_with_effective_parse_limits() -> None:
    options = DoclingPdfParser.pipeline_options(timeout_seconds=30)
    baseline = DoclingPdfParser.parser_manifest(
        options,
        ParseLimits(max_file_size_bytes=1_000_000, max_pages=5, timeout_seconds=30),
    )
    bounded = DoclingPdfParser.parser_manifest(
        options,
        ParseLimits(max_file_size_bytes=2_000_000, max_pages=10, timeout_seconds=30),
    )

    assert baseline.sha256 != bounded.sha256
