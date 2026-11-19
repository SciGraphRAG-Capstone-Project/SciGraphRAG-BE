"""Deterministic, provenance-preserving scientific chunk artifacts."""

import json
import re
from dataclasses import dataclass
from hashlib import sha256

from scigraphrag.pipeline.source.artifact import (
    CanonicalParseArtifact,
    JsonObject,
    JsonValue,
    ParsedElement,
    ParseLineage,
    PdfParseError,
)

_SECTION_LABELS = frozenset({"title", "section_header"})
_COMPONENT_LABELS = {
    "table": "table",
    "formula": "equation",
    "picture": "figure",
    "figure": "figure",
    "diagram": "diagram",
}
_CITATION_PATTERN = re.compile(r"\[(?P<numbers>\d+(?:\s*[,;-]\s*\d+)*)\]")
_LANGUAGE_PATTERN = re.compile(r"^(?:und|[A-Za-z]{2,8}(?:-[A-Za-z0-9]{1,8})*)$")


@dataclass(frozen=True, slots=True)
class ChunkingConfig:
    """Versioned technical bounds supplied by the owning processing configuration."""

    configuration_id: str
    max_characters: int
    chunker_version: str = "structure-aware-v1"

    def __post_init__(self) -> None:
        if not self.configuration_id.strip():
            raise ValueError("configuration_id must not be blank")
        if self.max_characters < 1:
            raise ValueError("max_characters must be positive")
        if not self.chunker_version.strip():
            raise ValueError("chunker_version must not be blank")

    def to_json(self) -> JsonObject:
        return {
            "configurationId": self.configuration_id,
            "maxCharacters": self.max_characters,
            "chunkerVersion": self.chunker_version,
        }


@dataclass(frozen=True, slots=True)
class MultimodalComponentRef:
    component_id: str
    kind: str
    source_ref: str
    page_numbers: tuple[int, ...]
    sha256: str

    def to_json(self) -> JsonObject:
        return {
            "componentId": self.component_id,
            "kind": self.kind,
            "sourceRef": self.source_ref,
            "pageNumbers": list(self.page_numbers),
            "sha256": self.sha256,
        }


@dataclass(frozen=True, slots=True)
class CitationAttribution:
    marker: str
    start_offset: int
    end_offset: int
    attribution: str
    target_reference_element_id: str | None

    def to_json(self) -> JsonObject:
        return {
            "marker": self.marker,
            "startOffset": self.start_offset,
            "endOffset": self.end_offset,
            "attribution": self.attribution,
            "targetReferenceElementId": self.target_reference_element_id,
        }


@dataclass(frozen=True, slots=True)
class ScientificChunk:
    chunk_id: str
    text: str
    start_offset: int
    end_offset: int
    page_numbers: tuple[int, ...]
    section_path: tuple[str, ...]
    source_element_ids: tuple[str, ...]
    component_refs: tuple[MultimodalComponentRef, ...]
    citations: tuple[CitationAttribution, ...]
    source_language: str
    source_attribution: str
    chunker_version: str
    sha256: str

    def to_json(self) -> JsonObject:
        return {
            "chunkId": self.chunk_id,
            "text": self.text,
            "startOffset": self.start_offset,
            "endOffset": self.end_offset,
            "pageNumbers": list(self.page_numbers),
            "sectionPath": list(self.section_path),
            "sourceElementIds": list(self.source_element_ids),
            "componentRefs": [component.to_json() for component in self.component_refs],
            "citations": [citation.to_json() for citation in self.citations],
            "sourceLanguage": self.source_language,
            "sourceAttribution": self.source_attribution,
            "chunkerVersion": self.chunker_version,
            "sha256": self.sha256,
        }


@dataclass(frozen=True, slots=True)
class ChunkArtifact:
    schema_version: int
    lineage: ParseLineage
    parse_artifact_sha256: str
    reference_text_sha256: str
    source_language: str
    configuration: ChunkingConfig
    chunks: tuple[ScientificChunk, ...]
    standalone_component_refs: tuple[MultimodalComponentRef, ...]
    artifact_sha256: str

    def to_json(self) -> JsonObject:
        return {
            "schemaVersion": self.schema_version,
            "lineage": self.lineage.to_json(),
            "parseArtifactSha256": self.parse_artifact_sha256,
            "referenceTextSha256": self.reference_text_sha256,
            "sourceLanguage": self.source_language,
            "configuration": self.configuration.to_json(),
            "chunks": [chunk.to_json() for chunk in self.chunks],
            "standaloneComponentRefs": [
                component.to_json() for component in self.standalone_component_refs
            ],
            "artifactSha256": self.artifact_sha256,
        }


def build_chunk_artifact(
    parse_artifact: CanonicalParseArtifact,
    *,
    configuration: ChunkingConfig,
    source_language: str = "und",
) -> ChunkArtifact:
    """Create exact-source chunks without model calls or offset rewriting."""
    language = _validated_language(source_language)
    reference_text = parse_artifact.reference_text
    components, component_anchors = _component_registry(parse_artifact)
    references = tuple(
        element for element in parse_artifact.elements if element.label.casefold() == "reference"
    )
    chunks: list[ScientificChunk] = []
    section_path: tuple[str, ...] = ()
    pending: list[ParsedElement] = []

    def flush() -> None:
        if not pending:
            return
        for start, end, elements in _bounded_spans(
            reference_text,
            tuple(pending),
            configuration.max_characters,
        ):
            chunks.append(
                _build_chunk(
                    parse_artifact=parse_artifact,
                    configuration=configuration,
                    source_language=language,
                    section_path=section_path,
                    start=start,
                    end=end,
                    elements=elements,
                    components=components,
                    component_anchors=component_anchors,
                    references=references,
                )
            )
        pending.clear()

    for element in parse_artifact.elements:
        _validate_element_slice(reference_text, element)
        normalized_label = element.label.casefold()
        if normalized_label in _SECTION_LABELS:
            flush()
            section_path = (element.text,)
        if pending and element.end_offset - pending[0].start_offset > configuration.max_characters:
            flush()
        pending.append(element)
    flush()

    linked_refs = {component.source_ref for chunk in chunks for component in chunk.component_refs}
    standalone = tuple(
        component
        for component in sorted(components.values(), key=lambda item: item.source_ref)
        if component.source_ref not in linked_refs
    )
    reference_hash = _text_sha256(reference_text)
    payload: JsonObject = {
        "schemaVersion": 1,
        "lineage": parse_artifact.lineage.to_json(),
        "parseArtifactSha256": parse_artifact.artifact_sha256,
        "referenceTextSha256": reference_hash,
        "sourceLanguage": language,
        "configuration": configuration.to_json(),
        "chunks": [chunk.to_json() for chunk in chunks],
        "standaloneComponentRefs": [component.to_json() for component in standalone],
    }
    return ChunkArtifact(
        schema_version=1,
        lineage=parse_artifact.lineage,
        parse_artifact_sha256=parse_artifact.artifact_sha256,
        reference_text_sha256=reference_hash,
        source_language=language,
        configuration=configuration,
        chunks=tuple(chunks),
        standalone_component_refs=standalone,
        artifact_sha256=_json_sha256(payload),
    )


def _build_chunk(
    *,
    parse_artifact: CanonicalParseArtifact,
    configuration: ChunkingConfig,
    source_language: str,
    section_path: tuple[str, ...],
    start: int,
    end: int,
    elements: tuple[ParsedElement, ...],
    components: dict[str, MultimodalComponentRef],
    component_anchors: dict[str, frozenset[str]],
    references: tuple[ParsedElement, ...],
) -> ScientificChunk:
    text = parse_artifact.reference_text[start:end]
    text_hash = _text_sha256(text)
    identity = (
        f"{parse_artifact.lineage.source_id}:{parse_artifact.artifact_sha256}:"
        f"{configuration.chunker_version}:{start}:{end}:{text_hash}"
    )
    element_refs = {element.source_ref for element in elements}
    citations = _citation_attributions(text, start, references)
    return ScientificChunk(
        chunk_id=_text_sha256(identity),
        text=text,
        start_offset=start,
        end_offset=end,
        page_numbers=tuple(sorted({page for element in elements for page in element.page_numbers})),
        section_path=section_path,
        source_element_ids=tuple(element.element_id for element in elements),
        component_refs=tuple(
            components[source_ref]
            for source_ref in sorted(components)
            if source_ref in element_refs
            or not component_anchors[source_ref].isdisjoint(element_refs)
        ),
        citations=citations,
        source_language=source_language,
        source_attribution="source_paper",
        chunker_version=configuration.chunker_version,
        sha256=text_hash,
    )


def _bounded_spans(
    reference_text: str,
    elements: tuple[ParsedElement, ...],
    max_characters: int,
) -> tuple[tuple[int, int, tuple[ParsedElement, ...]], ...]:
    start = elements[0].start_offset
    end = elements[-1].end_offset
    if end - start <= max_characters:
        return ((start, end, elements),)
    if len(elements) > 1:
        midpoint = max(1, len(elements) // 2)
        return _bounded_spans(reference_text, elements[:midpoint], max_characters) + _bounded_spans(
            reference_text,
            elements[midpoint:],
            max_characters,
        )
    return tuple(
        (span_start, span_end, elements)
        for span_start, span_end in _split_text_span(
            reference_text,
            start,
            end,
            max_characters,
        )
    )


def _split_text_span(
    text: str,
    start: int,
    end: int,
    max_characters: int,
) -> tuple[tuple[int, int], ...]:
    spans: list[tuple[int, int]] = []
    cursor = start
    while cursor < end:
        candidate_end = min(cursor + max_characters, end)
        if candidate_end < end:
            boundary = max(
                text.rfind("\n", cursor + 1, candidate_end + 1),
                text.rfind(". ", cursor + 1, candidate_end + 1),
                text.rfind(" ", cursor + 1, candidate_end + 1),
            )
            if boundary > cursor:
                candidate_end = boundary + (2 if text[boundary : boundary + 2] == ". " else 1)
        spans.append((cursor, candidate_end))
        cursor = candidate_end
    return tuple(spans)


def _citation_attributions(
    text: str,
    chunk_start: int,
    references: tuple[ParsedElement, ...],
) -> tuple[CitationAttribution, ...]:
    citations: list[CitationAttribution] = []
    for match in _CITATION_PATTERN.finditer(text):
        numbers = tuple(int(value) for value in re.findall(r"\d+", match.group("numbers")))
        target = (
            references[numbers[0] - 1].element_id
            if numbers and numbers[0] <= len(references)
            else None
        )
        citations.append(
            CitationAttribution(
                marker=match.group(0),
                start_offset=chunk_start + match.start(),
                end_offset=chunk_start + match.end(),
                attribution="cited_work",
                target_reference_element_id=target,
            )
        )
    return tuple(citations)


def _component_registry(
    artifact: CanonicalParseArtifact,
) -> tuple[dict[str, MultimodalComponentRef], dict[str, frozenset[str]]]:
    registry: dict[str, MultimodalComponentRef] = {}
    anchors: dict[str, frozenset[str]] = {}
    for element in artifact.elements:
        if kind := _COMPONENT_LABELS.get(element.label.casefold()):
            registry[element.source_ref] = _component(
                artifact.lineage.source_id,
                kind,
                element.source_ref,
                element.page_numbers,
                element.to_json(),
            )
            anchors[element.source_ref] = frozenset({element.source_ref})
    for collection_name, kind in (("pictures", "figure"), ("tables", "table")):
        collection = artifact.docling_document.get(collection_name, [])
        if not isinstance(collection, list):
            raise PdfParseError(f"Docling {collection_name} collection must be a list")
        for index, raw_component in enumerate(collection):
            if not isinstance(raw_component, dict):
                raise PdfParseError(f"Docling {collection_name} item must be an object")
            source_ref = raw_component.get("self_ref", f"#/{collection_name}/{index}")
            if not isinstance(source_ref, str):
                raise PdfParseError("Docling component self_ref must be a string")
            if source_ref not in registry:
                registry[source_ref] = _component(
                    artifact.lineage.source_id,
                    kind,
                    source_ref,
                    _component_pages(raw_component),
                    raw_component,
                )
            anchors[source_ref] = _component_anchors(raw_component)
    return registry, anchors


def _component(
    source_id: object,
    kind: str,
    source_ref: str,
    pages: tuple[int, ...],
    payload: JsonObject,
) -> MultimodalComponentRef:
    payload_hash = _json_sha256(payload)
    return MultimodalComponentRef(
        component_id=_text_sha256(f"{source_id}:{source_ref}:{kind}:{payload_hash}"),
        kind=kind,
        source_ref=source_ref,
        page_numbers=tuple(sorted(set(pages))),
        sha256=payload_hash,
    )


def _component_pages(component: JsonObject) -> tuple[int, ...]:
    provenance = component.get("prov", [])
    if not isinstance(provenance, list):
        return ()
    pages: set[int] = set()
    for item in provenance:
        if isinstance(item, dict):
            page_number = item.get("page_no")
            if isinstance(page_number, int):
                pages.add(page_number)
    return tuple(sorted(pages))


def _component_anchors(component: JsonObject) -> frozenset[str]:
    anchors: set[str] = set()
    for field in ("captions", "references"):
        references = component.get(field, [])
        if not isinstance(references, list):
            continue
        for reference in references:
            if not isinstance(reference, dict):
                continue
            value = reference.get("$ref", reference.get("cref"))
            if isinstance(value, str):
                anchors.add(value)
    return frozenset(anchors)


def _validate_element_slice(reference_text: str, element: ParsedElement) -> None:
    if reference_text[element.start_offset : element.end_offset] != element.text:
        raise PdfParseError(f"Parsed element offset mismatch: {element.element_id}")


def _validated_language(value: str) -> str:
    language = value.strip()
    if not _LANGUAGE_PATTERN.fullmatch(language):
        raise ValueError("source_language must be a BCP 47-like tag or 'und'")
    return language.casefold()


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
