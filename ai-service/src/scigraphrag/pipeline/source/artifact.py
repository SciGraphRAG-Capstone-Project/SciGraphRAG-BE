"""Deterministic, transport-neutral canonical PDF parse artifact."""

import json
from dataclasses import dataclass
from hashlib import sha256
from pathlib import Path
from uuid import UUID

type JsonScalar = str | int | float | bool | None
type JsonValue = JsonScalar | list[JsonValue] | dict[str, JsonValue]
type JsonObject = dict[str, JsonValue]


class PdfParseError(RuntimeError):
    """Base error for a PDF that cannot produce a trustworthy parse artifact."""


class ScannedOnlyPdfError(PdfParseError):
    """Raised when OCR-disabled parsing finds no machine-readable source text."""


@dataclass(frozen=True, slots=True)
class ParseLimits:
    """Explicit technical bounds supplied by the owning processing configuration."""

    max_file_size_bytes: int
    max_pages: int
    timeout_seconds: float

    def __post_init__(self) -> None:
        if self.max_file_size_bytes < 1:
            raise ValueError("max_file_size_bytes must be positive")
        if self.max_pages < 1:
            raise ValueError("max_pages must be positive")
        if self.timeout_seconds <= 0:
            raise ValueError("timeout_seconds must be positive")


@dataclass(frozen=True, slots=True)
class ParseLineage:
    project_id: UUID
    paper_id: UUID
    source_id: UUID
    processing_run_id: UUID
    job_id: UUID
    configuration_id: str
    correlation_id: UUID

    def to_json(self) -> JsonObject:
        return {
            "projectId": str(self.project_id),
            "paperId": str(self.paper_id),
            "sourceId": str(self.source_id),
            "processingRunId": str(self.processing_run_id),
            "jobId": str(self.job_id),
            "configurationId": self.configuration_id,
            "correlationId": str(self.correlation_id),
        }


@dataclass(frozen=True, slots=True)
class PdfParseRequest:
    source_path: Path
    lineage: ParseLineage
    limits: ParseLimits


@dataclass(frozen=True, slots=True)
class RawParsedElement:
    label: str
    text: str
    page_numbers: tuple[int, ...]
    source_ref: str


@dataclass(frozen=True, slots=True)
class ParsedElement:
    element_id: str
    label: str
    text: str
    start_offset: int
    end_offset: int
    page_numbers: tuple[int, ...]
    source_ref: str
    sha256: str

    def to_json(self) -> JsonObject:
        return {
            "elementId": self.element_id,
            "label": self.label,
            "text": self.text,
            "startOffset": self.start_offset,
            "endOffset": self.end_offset,
            "pageNumbers": list(self.page_numbers),
            "sourceRef": self.source_ref,
            "sha256": self.sha256,
        }


@dataclass(frozen=True, slots=True)
class ParserManifest:
    parser: str
    packages: tuple[tuple[str, str], ...]
    configuration: tuple[tuple[str, JsonScalar], ...]
    sha256: str

    def to_json(self) -> JsonObject:
        return {
            "parser": self.parser,
            "packages": dict(self.packages),
            "configuration": dict(self.configuration),
            "sha256": self.sha256,
        }


@dataclass(frozen=True, slots=True)
class CanonicalParseArtifact:
    schema_version: int
    lineage: ParseLineage
    source_sha256: str
    document_sha256: str
    reference_text: str
    elements: tuple[ParsedElement, ...]
    docling_document: JsonObject
    parser_manifest: ParserManifest
    conversion_status: str
    issues: tuple[str, ...]
    artifact_sha256: str

    def to_json(self) -> JsonObject:
        return {
            "schemaVersion": self.schema_version,
            "lineage": self.lineage.to_json(),
            "sourceSha256": self.source_sha256,
            "documentSha256": self.document_sha256,
            "referenceText": self.reference_text,
            "elements": [element.to_json() for element in self.elements],
            "doclingDocument": self.docling_document,
            "parserManifest": self.parser_manifest.to_json(),
            "conversionStatus": self.conversion_status,
            "issues": list(self.issues),
            "artifactSha256": self.artifact_sha256,
        }


def ensure_json_object(value: object) -> JsonObject:
    """Narrow untrusted provider output to the supported JSON value tree."""
    narrowed = _ensure_json_value(value)
    if not isinstance(narrowed, dict):
        raise PdfParseError("Docling document must serialize to a JSON object")
    return narrowed


def build_parser_manifest(
    *,
    parser: str,
    packages: dict[str, str],
    configuration: dict[str, JsonScalar],
) -> ParserManifest:
    package_items = tuple(sorted(packages.items()))
    configuration_items = tuple(sorted(configuration.items()))
    payload: JsonObject = {
        "parser": parser,
        "packages": dict(package_items),
        "configuration": dict(configuration_items),
    }
    return ParserManifest(
        parser=parser,
        packages=package_items,
        configuration=configuration_items,
        sha256=_json_sha256(payload),
    )


def build_canonical_artifact(
    *,
    request: PdfParseRequest,
    source_sha256: str,
    docling_document: JsonObject,
    raw_elements: list[RawParsedElement],
    parser_manifest: ParserManifest,
    conversion_status: str,
    issues: tuple[str, ...],
) -> CanonicalParseArtifact:
    """Build stable text offsets and integrity hashes without Docling dependencies."""
    elements: list[ParsedElement] = []
    text_parts: list[str] = []
    cursor = 0
    for ordinal, raw in enumerate(raw_elements):
        text = raw.text.strip()
        if not text:
            continue
        if text_parts:
            text_parts.append("\n\n")
            cursor += 2
        start = cursor
        text_parts.append(text)
        cursor += len(text)
        element_digest = _text_sha256(text)
        element_identity = (
            f"{request.lineage.source_id}:{ordinal}:{raw.label}:{raw.source_ref}:{element_digest}"
        )
        elements.append(
            ParsedElement(
                element_id=_text_sha256(element_identity),
                label=raw.label,
                text=text,
                start_offset=start,
                end_offset=cursor,
                page_numbers=tuple(sorted(set(raw.page_numbers))),
                source_ref=raw.source_ref,
                sha256=element_digest,
            )
        )

    reference_text = "".join(text_parts)
    if not reference_text.strip():
        raise ScannedOnlyPdfError("OCR-disabled parsing found no machine-readable text in the PDF")

    document_sha256 = _json_sha256(docling_document)
    payload: JsonObject = {
        "schemaVersion": 1,
        "lineage": request.lineage.to_json(),
        "sourceSha256": source_sha256,
        "documentSha256": document_sha256,
        "referenceText": reference_text,
        "elements": [element.to_json() for element in elements],
        "doclingDocument": docling_document,
        "parserManifest": parser_manifest.to_json(),
        "conversionStatus": conversion_status,
        "issues": list(issues),
    }
    return CanonicalParseArtifact(
        schema_version=1,
        lineage=request.lineage,
        source_sha256=source_sha256,
        document_sha256=document_sha256,
        reference_text=reference_text,
        elements=tuple(elements),
        docling_document=docling_document,
        parser_manifest=parser_manifest,
        conversion_status=conversion_status,
        issues=issues,
        artifact_sha256=_json_sha256(payload),
    )


def file_sha256(path: Path) -> str:
    digest = sha256()
    with path.open("rb") as source:
        for block in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def _ensure_json_value(value: object) -> JsonValue:
    if value is None or isinstance(value, str | bool | int | float):
        return value
    if isinstance(value, list):
        return [_ensure_json_value(item) for item in value]
    if isinstance(value, dict):
        result: JsonObject = {}
        for key, item in value.items():
            if not isinstance(key, str):
                raise PdfParseError("Docling JSON object contains a non-string key")
            result[key] = _ensure_json_value(item)
        return result
    raise PdfParseError(f"Docling output contains unsupported JSON type: {type(value).__name__}")


def _json_sha256(value: JsonValue) -> str:
    encoded = json.dumps(
        value,
        ensure_ascii=False,
        separators=(",", ":"),
        sort_keys=True,
    ).encode("utf-8")
    return sha256(encoded).hexdigest()


def _text_sha256(value: str) -> str:
    return sha256(value.encode("utf-8")).hexdigest()
