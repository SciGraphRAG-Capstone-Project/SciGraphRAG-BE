from dataclasses import replace
from pathlib import Path
from uuid import UUID

import pytest

from scigraphrag.pipeline.chunking.artifact import ChunkingConfig, build_chunk_artifact
from scigraphrag.pipeline.source.artifact import (
    CanonicalParseArtifact,
    ParseLimits,
    ParseLineage,
    PdfParseError,
    PdfParseRequest,
    RawParsedElement,
    build_canonical_artifact,
    build_parser_manifest,
)


@pytest.mark.unit
def test_builds_semantic_chunks_with_exact_multilingual_lineage() -> None:
    parsed = _parse_artifact()
    config = ChunkingConfig(configuration_id="chunk-v1", max_characters=180)

    first = build_chunk_artifact(parsed, configuration=config, source_language="vi")
    second = build_chunk_artifact(parsed, configuration=config, source_language="VI")

    assert first.artifact_sha256 == second.artifact_sha256
    assert first.lineage == parsed.lineage
    assert first.parse_artifact_sha256 == parsed.artifact_sha256
    assert first.source_language == "vi"
    assert first.to_json()["configuration"] == config.to_json()
    assert len(first.reference_text_sha256) == 64
    assert len(first.chunks) >= 3
    for chunk in first.chunks:
        assert parsed.reference_text[chunk.start_offset : chunk.end_offset] == chunk.text
        assert chunk.source_language == "vi"
        assert chunk.source_attribution == "source_paper"
        assert chunk.chunker_version == "semantic-v1"
        assert len(chunk.sha256) == 64

    results_chunks = [chunk for chunk in first.chunks if chunk.section_path == ("Results",)]
    assert results_chunks
    assert all(len(chunk.text) <= config.max_characters for chunk in first.chunks)


@pytest.mark.unit
def test_starts_a_new_chunk_at_a_low_similarity_semantic_boundary() -> None:
    parsed = _parse_artifact(
        raw_elements=[
            RawParsedElement("title", "Study", (1,), "#/texts/0"),
            RawParsedElement("text", "Graph retrieval improves search quality.", (1,), "#/texts/1"),
            RawParsedElement(
                "text", "Retrieval quality improves with graph context.", (1,), "#/texts/2"
            ),
            RawParsedElement(
                "text", "The trial reports adverse clinical events.", (1,), "#/texts/3"
            ),
        ]
    )
    artifact = build_chunk_artifact(
        parsed,
        configuration=ChunkingConfig(
            configuration_id="semantic-test",
            max_characters=500,
            min_characters=20,
            similarity_threshold=0.5,
            semantic_model="test-embedding-v1",
        ),
        semantic_vectors=((0.0, 0.0), (1.0, 0.0), (0.9, 0.1), (0.0, 1.0)),
    )

    assert len(artifact.chunks) == 2
    assert "graph context" in artifact.chunks[0].text
    assert artifact.chunks[1].text == "The trial reports adverse clinical events."


@pytest.mark.unit
def test_links_captioned_components_and_retains_unreferenced_picture_standalone() -> None:
    artifact = build_chunk_artifact(
        _parse_artifact(),
        configuration=ChunkingConfig(configuration_id="chunk-v1", max_characters=180),
    )

    linked = {
        (component.kind, component.source_ref)
        for chunk in artifact.chunks
        for component in chunk.component_refs
    }
    standalone = {
        (component.kind, component.source_ref) for component in artifact.standalone_component_refs
    }

    assert ("table", "#/tables/0") in linked
    assert ("equation", "#/texts/3") in linked
    assert ("figure", "#/pictures/0") in linked
    assert ("figure", "#/pictures/1") in standalone
    assert all(len(component.sha256) == 64 for component in artifact.standalone_component_refs)


@pytest.mark.unit
def test_marks_inline_citation_as_cited_work_and_resolves_reference() -> None:
    parsed = _parse_artifact()
    artifact = build_chunk_artifact(
        parsed,
        configuration=ChunkingConfig(configuration_id="chunk-v1", max_characters=180),
    )

    citations = [citation for chunk in artifact.chunks for citation in chunk.citations]

    assert len(citations) == 1
    citation = citations[0]
    assert citation.marker == "[1]"
    assert citation.attribution == "cited_work"
    assert citation.target_reference_element_id == parsed.elements[-1].element_id
    assert parsed.reference_text[citation.start_offset : citation.end_offset] == "[1]"


@pytest.mark.unit
def test_zero_citation_marker_without_references_remains_unresolved() -> None:
    parsed = _parse_artifact(
        raw_elements=[RawParsedElement("text", "The measured value is [0].", (1,), "#/texts/0")]
    )
    artifact = build_chunk_artifact(
        parsed,
        configuration=ChunkingConfig(configuration_id="chunk-v1", max_characters=180),
    )

    citations = [citation for chunk in artifact.chunks for citation in chunk.citations]
    assert len(citations) == 1
    assert citations[0].marker == "[0]"
    assert citations[0].target_reference_element_id is None


@pytest.mark.unit
def test_splits_oversized_element_at_source_boundaries_without_rewriting() -> None:
    parsed = _parse_artifact(
        raw_elements=[
            RawParsedElement(
                "text",
                "First sentence preserves meaning. Second sentence also remains exact.",
                (1,),
                "#/texts/0",
            )
        ]
    )

    artifact = build_chunk_artifact(
        parsed,
        configuration=ChunkingConfig(configuration_id="small", max_characters=35),
        source_language="en-US",
    )

    assert len(artifact.chunks) == 2
    assert "".join(chunk.text for chunk in artifact.chunks) == parsed.reference_text
    assert all(len(chunk.text) <= 35 for chunk in artifact.chunks)
    assert artifact.source_language == "en-us"


@pytest.mark.unit
def test_hash_changes_with_effective_chunking_configuration() -> None:
    parsed = _parse_artifact()

    compact = build_chunk_artifact(
        parsed,
        configuration=ChunkingConfig(configuration_id="compact", max_characters=35),
    )
    broad = build_chunk_artifact(
        parsed,
        configuration=ChunkingConfig(configuration_id="broad", max_characters=180),
    )

    assert compact.artifact_sha256 != broad.artifact_sha256
    assert compact.chunks != broad.chunks


@pytest.mark.unit
def test_rejects_tampered_parse_offsets() -> None:
    parsed = _parse_artifact()
    tampered_element = replace(parsed.elements[0], start_offset=1)
    tampered = replace(parsed, elements=(tampered_element, *parsed.elements[1:]))

    with pytest.raises(PdfParseError, match="offset mismatch"):
        build_chunk_artifact(
            tampered,
            configuration=ChunkingConfig(configuration_id="chunk-v1", max_characters=180),
        )


@pytest.mark.unit
@pytest.mark.parametrize(
    ("configuration", "language", "message"),
    [
        (ChunkingConfig, "und", "configuration_id"),
        (None, "not a language tag!", "source_language"),
    ],
)
def test_rejects_invalid_configuration_or_language(
    configuration: object,
    language: str,
    message: str,
) -> None:
    if configuration is ChunkingConfig:
        with pytest.raises(ValueError, match=message):
            ChunkingConfig(configuration_id=" ", max_characters=100)
        return

    with pytest.raises(ValueError, match=message):
        build_chunk_artifact(
            _parse_artifact(),
            configuration=ChunkingConfig(configuration_id="chunk-v1", max_characters=100),
            source_language=language,
        )


def _parse_artifact(
    *,
    raw_elements: list[RawParsedElement] | None = None,
) -> CanonicalParseArtifact:
    elements = raw_elements or [
        RawParsedElement("title", "Multilingual Study", (1,), "#/texts/0"),
        RawParsedElement("section_header", "Results", (1,), "#/texts/1"),
        RawParsedElement(
            "text",
            "Kết quả cho thấy độ chính xác tăng [1] trong bộ dữ liệu thử nghiệm.",
            (1,),
            "#/texts/2",
        ),
        RawParsedElement(
            "table",
            "| Method | Score |\n|---|---|\n| GraphRAG | 0.91 |",
            (1,),
            "#/tables/0",
        ),
        RawParsedElement("formula", "x = y + \\frac{a+b}{c}", (2,), "#/texts/3"),
        RawParsedElement("reference", "Smith et al. Scientific Study. 2025.", (2,), "#/texts/4"),
    ]
    return build_canonical_artifact(
        request=PdfParseRequest(
            source_path=Path("synthetic.pdf"),
            lineage=ParseLineage(
                project_id=UUID("30000000-0000-0000-0000-000000000001"),
                paper_id=UUID("30000000-0000-0000-0000-000000000002"),
                source_id=UUID("30000000-0000-0000-0000-000000000003"),
                processing_run_id=UUID("30000000-0000-0000-0000-000000000004"),
                job_id=UUID("30000000-0000-0000-0000-000000000005"),
                configuration_id="docling-pdf-v1",
                correlation_id=UUID("30000000-0000-0000-0000-000000000006"),
            ),
            limits=ParseLimits(
                max_file_size_bytes=1_000_000,
                max_pages=10,
                timeout_seconds=60,
            ),
        ),
        source_sha256="a" * 64,
        docling_document={
            "name": "multilingual-study",
            "pictures": [
                {
                    "self_ref": "#/pictures/0",
                    "label": "picture",
                    "prov": [{"page_no": 2}],
                    "captions": [{"$ref": "#/texts/2"}],
                },
                {
                    "self_ref": "#/pictures/1",
                    "label": "picture",
                    "prov": [{"page_no": 2}],
                },
            ],
            "tables": [{"self_ref": "#/tables/0", "prov": [{"page_no": 1}]}],
        },
        raw_elements=elements,
        parser_manifest=build_parser_manifest(
            parser="docling-standard-pdf",
            packages={"docling": "2.148.0"},
            configuration={"doOcr": False},
        ),
        conversion_status="success",
        issues=(),
    )
