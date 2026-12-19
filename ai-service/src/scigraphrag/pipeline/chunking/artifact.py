"""Deterministic, provenance-preserving scientific chunk artifacts."""

import json
import re
from dataclasses import dataclass
from hashlib import sha256
from math import sqrt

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
    min_characters: int = 1
    similarity_threshold: float = 0.35
    semantic_model: str = "lexical-fallback-v1"
    chunker_version: str = "semantic-v1"

    def __post_init__(self) -> None:
        if not self.configuration_id.strip():
            raise ValueError("configuration_id must not be blank")
        if self.max_characters < 1:
            raise ValueError("max_characters must be positive")
        if self.min_characters < 1 or self.min_characters > self.max_characters:
            raise ValueError("min_characters must be within [1, max_characters]")
        if not 0.0 <= self.similarity_threshold <= 1.0:
            raise ValueError("similarity_threshold must be within [0,1]")
        if not self.semantic_model.strip():
            raise ValueError("semantic_model must not be blank")
        if not self.chunker_version.strip():
            raise ValueError("chunker_version must not be blank")

    def to_json(self) -> JsonObject:
        return {
            "configurationId": self.configuration_id,
            "maxCharacters": self.max_characters,
            "minCharacters": self.min_characters,
            "similarityThreshold": self.similarity_threshold,
            "semanticModel": self.semantic_model,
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
    semantic_vectors: tuple[tuple[float, ...], ...] | None = None,
) -> ChunkArtifact:
    """Create semantic-boundary chunks without rewriting immutable source text."""
    language = _validated_language(source_language)
    reference_text = parse_artifact.reference_text
    components, component_anchors = _component_registry(parse_artifact)
    references = tuple(
        element for element in parse_artifact.elements if element.label.casefold() == "reference"
    )
    units = _semantic_units(parse_artifact, configuration.max_characters)
    vectors = semantic_vectors or tuple(
        _lexical_semantic_vector(reference_text[unit.start : unit.end]) for unit in units
    )
    _validate_semantic_vectors(units, vectors)
    chunks: list[ScientificChunk] = []
    section_path: tuple[str, ...] = ()
    pending: list[_SemanticUnit] = []
    previous_vector: tuple[float, ...] | None = None

    def flush() -> None:
        nonlocal previous_vector
        if not pending:
            return
        chunks.append(
            _build_chunk(
                parse_artifact=parse_artifact,
                configuration=configuration,
                source_language=language,
                section_path=section_path,
                start=pending[0].start,
                end=pending[-1].end,
                elements=_unit_elements(tuple(pending)),
                components=components,
                component_anchors=component_anchors,
                references=references,
            )
        )
        pending.clear()
        previous_vector = None

    for unit, vector in zip(units, vectors, strict=True):
        normalized_label = unit.elements[0].label.casefold()
        if normalized_label in _SECTION_LABELS:
            flush()
            section_path = (unit.elements[0].text,)
        proposed_size = unit.end - pending[0].start if pending else unit.end - unit.start
        if pending and proposed_size > configuration.max_characters:
            flush()
        elif (
            pending
            and previous_vector is not None
            and pending[-1].end - pending[0].start >= configuration.min_characters
            and _cosine_similarity(previous_vector, vector) < configuration.similarity_threshold
        ):
            flush()
        pending.append(unit)
        if normalized_label not in _SECTION_LABELS:
            previous_vector = vector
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


@dataclass(frozen=True, slots=True)
class _SemanticUnit:
    start: int
    end: int
    elements: tuple[ParsedElement, ...]


def semantic_chunk_inputs(
    parse_artifact: CanonicalParseArtifact, max_characters: int
) -> tuple[str, ...]:
    """Return the exact source spans that require semantic embeddings."""
    if max_characters < 1:
        raise ValueError("max_characters must be positive")
    return tuple(
        parse_artifact.reference_text[unit.start : unit.end]
        for unit in _semantic_units(parse_artifact, max_characters)
    )


def _semantic_units(
    parse_artifact: CanonicalParseArtifact, max_characters: int
) -> tuple[_SemanticUnit, ...]:
    units: list[_SemanticUnit] = []
    for element in parse_artifact.elements:
        _validate_element_slice(parse_artifact.reference_text, element)
        spans = (
            ((element.start_offset, element.end_offset),)
            if element.end_offset - element.start_offset <= max_characters
            else _split_text_span(
                parse_artifact.reference_text,
                element.start_offset,
                element.end_offset,
                max_characters,
            )
        )
        units.extend(_SemanticUnit(start, end, (element,)) for start, end in spans)
    return tuple(units)


def _unit_elements(units: tuple[_SemanticUnit, ...]) -> tuple[ParsedElement, ...]:
    result: list[ParsedElement] = []
    seen: set[str] = set()
    for unit in units:
        for element in unit.elements:
            if element.element_id not in seen:
                result.append(element)
                seen.add(element.element_id)
    return tuple(result)


def _validate_semantic_vectors(
    units: tuple[_SemanticUnit, ...], vectors: tuple[tuple[float, ...], ...]
) -> None:
    if len(vectors) != len(units):
        raise ValueError("semantic vector count must match semantic chunk inputs")
    if not units:
        return
    dimensions = {len(vector) for vector in vectors}
    if dimensions == {0} or len(dimensions) != 1:
        raise ValueError("semantic vectors must have one non-zero shared dimension")
    if any(not all(float("-inf") < value < float("inf") for value in vector) for vector in vectors):
        raise ValueError("semantic vectors must contain only finite values")


def _cosine_similarity(left: tuple[float, ...], right: tuple[float, ...]) -> float:
    numerator = sum(a * b for a, b in zip(left, right, strict=True))
    left_norm = sqrt(sum(value * value for value in left))
    right_norm = sqrt(sum(value * value for value in right))
    if left_norm == 0.0 or right_norm == 0.0:
        return 0.0
    return numerator / (left_norm * right_norm)


def _lexical_semantic_vector(text: str) -> tuple[float, ...]:
    vector = [0.0] * 64
    for token in re.findall(r"\w+", text.casefold(), flags=re.UNICODE):
        digest = sha256(token.encode("utf-8")).digest()
        vector[int.from_bytes(digest[:2], "big") % len(vector)] += 1.0
    return tuple(vector)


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
            if numbers and 1 <= numbers[0] <= len(references)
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
