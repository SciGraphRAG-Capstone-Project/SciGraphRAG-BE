import pytest

from scigraphrag.infrastructure.paper_sources.docling_parser import DoclingPdfParser


@pytest.mark.unit
def test_uses_locked_ocr_table_formula_and_remote_service_profile() -> None:
    options = DoclingPdfParser.pipeline_options(timeout_seconds=30)
    manifest = DoclingPdfParser.parser_manifest(options)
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
