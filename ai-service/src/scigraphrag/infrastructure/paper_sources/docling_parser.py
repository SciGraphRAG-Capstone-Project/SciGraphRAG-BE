"""Canonical Docling standard-PDF adapter for machine-readable scientific papers."""

from importlib.metadata import version
from pathlib import Path

from docling.datamodel.base_models import ConversionStatus, InputFormat
from docling.datamodel.pipeline_options import (
    PdfPipelineOptions,
    TableFormerMode,
    TableStructureOptions,
)
from docling.document_converter import DocumentConverter, PdfFormatOption
from docling_core.types.doc.items.table.table import TableItem
from docling_core.types.doc.items.text import TextItem

from scigraphrag.pipeline.source.artifact import (
    CanonicalParseArtifact,
    ParseLimits,
    ParserManifest,
    PdfParseError,
    PdfParseRequest,
    RawParsedElement,
    build_canonical_artifact,
    build_parser_manifest,
    ensure_json_object,
    file_sha256,
)

_PACKAGE_NAMES = (
    "docling",
    "docling-core",
    "docling-ibm-models",
    "docling-parse",
    "qwen-vl-utils",
    "transformers",
)


class DoclingPdfParser:
    """Parse PDFs with the locked PIPE-PROD-01 standard pipeline profile."""

    def parse(self, request: PdfParseRequest) -> CanonicalParseArtifact:
        source_path = self._validated_source(request.source_path)
        options = self.pipeline_options(request.limits.timeout_seconds)
        converter = DocumentConverter(
            allowed_formats=[InputFormat.PDF],
            format_options={
                InputFormat.PDF: PdfFormatOption(pipeline_options=options),
            },
        )
        result = converter.convert(
            source_path,
            raises_on_error=False,
            max_num_pages=request.limits.max_pages,
            max_file_size=request.limits.max_file_size_bytes,
        )
        if result.status not in {
            ConversionStatus.SUCCESS,
            ConversionStatus.PARTIAL_SUCCESS,
        }:
            raise PdfParseError(f"Docling conversion failed with status {result.status.value}")

        document = result.document
        raw_elements: list[RawParsedElement] = []
        for item, _level in document.iterate_items(traverse_pictures=True):
            if isinstance(item, TableItem):
                text = item.export_to_markdown(doc=document)
            elif isinstance(item, TextItem):
                text = item.text
            else:
                continue
            raw_elements.append(
                RawParsedElement(
                    label=item.label.value,
                    text=text,
                    page_numbers=tuple(prov.page_no for prov in item.prov),
                    source_ref=item.self_ref,
                )
            )

        issues = tuple(sorted({error.category.value for error in result.errors}))
        return build_canonical_artifact(
            request=request,
            source_sha256=file_sha256(source_path),
            docling_document=ensure_json_object(document.export_to_dict()),
            raw_elements=raw_elements,
            parser_manifest=self.parser_manifest(options, request.limits),
            conversion_status=result.status.value,
            issues=issues,
        )

    @staticmethod
    def pipeline_options(timeout_seconds: float) -> PdfPipelineOptions:
        options = PdfPipelineOptions(
            document_timeout=timeout_seconds,
            do_ocr=False,
            do_table_structure=True,
            do_formula_enrichment=True,
            generate_page_images=True,
            generate_picture_images=True,
            generate_table_images=True,
            do_picture_classification=False,
            do_picture_description=False,
            enable_remote_services=False,
            allow_external_plugins=False,
            table_structure_options=TableStructureOptions(mode=TableFormerMode.ACCURATE),
        )
        return options

    @staticmethod
    def parser_manifest(options: PdfPipelineOptions, limits: ParseLimits) -> ParserManifest:
        table_options = options.table_structure_options
        if not isinstance(table_options, TableStructureOptions):
            raise PdfParseError("Docling table structure profile must use TableFormer")
        generate_table_images = options.__dict__.get("generate_table_images")
        if not isinstance(generate_table_images, bool):
            raise PdfParseError("Docling table image generation profile must be boolean")
        return build_parser_manifest(
            parser="docling-standard-pdf",
            packages={package: version(package) for package in _PACKAGE_NAMES},
            configuration={
                "allowExternalPlugins": options.allow_external_plugins,
                "doFormulaEnrichment": options.do_formula_enrichment,
                "doOcr": options.do_ocr,
                "doPictureClassification": options.do_picture_classification,
                "doPictureDescription": options.do_picture_description,
                "doTableStructure": options.do_table_structure,
                "enableRemoteServices": options.enable_remote_services,
                "generatePageImages": options.generate_page_images,
                "generatePictureImages": options.generate_picture_images,
                "generateTableImages": generate_table_images,
                "documentTimeout": options.document_timeout,
                "maxFileSizeBytes": limits.max_file_size_bytes,
                "maxPages": limits.max_pages,
                "tableMode": table_options.mode.value,
            },
        )

    @staticmethod
    def _validated_source(source_path: Path) -> Path:
        path = source_path.resolve(strict=True)
        if not path.is_file() or path.suffix.lower() != ".pdf":
            raise PdfParseError("Source must be an existing PDF file")
        return path
