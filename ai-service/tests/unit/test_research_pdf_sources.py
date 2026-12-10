"""The PDF boundary must feed the original SciGraph K1/K2 types without labels."""

from hashlib import sha256

import numpy as np
import pytest
from tests.unit.test_graph_build_pipeline import _manifest

from scigraph.config import ChunkingSection, EmbeddingSection
from scigraph.text.chunking import chunk_corpus, split_corpus_sentences
from scigraphrag.pipeline.graph.research_sources import pdf_sources


@pytest.mark.unit
def test_verified_pdf_text_uses_research_sentence_and_semantic_chunking() -> None:
    manifest = _manifest()
    paper = manifest.papers[0]
    text = "Aspirin reduces fever. The trial included adults. Results were significant."
    parsed = {
        "lineage": {
            "projectId": str(manifest.projectId),
            "paperId": str(paper.paperId),
            "sourceId": str(paper.sourceId),
            "processingRunId": str(paper.processing.runId),
        },
        "sourceSha256": paper.sha256,
        "referenceText": text,
        "elements": [{"label": "title", "text": "Clinical Trial"}],
    }
    loaded = pdf_sources(manifest, (parsed,))
    assert loaded.questions == loaded.gold == []
    assert loaded.sources[0].title == "Clinical Trial"
    assert loaded.sources[0].text_sha256 == sha256(text.encode()).hexdigest()

    sentences = split_corpus_sentences(loaded.sources)
    assert [sentence.text for sentence in sentences] == [
        "Aspirin reduces fever.",
        "The trial included adults.",
        "Results were significant.",
    ]
    vectors = np.asarray([(1.0, 0.0), (1.0, 0.0), (0.0, 1.0)], dtype=np.float32)
    result = chunk_corpus(
        loaded.sources,
        sentences,
        vectors,
        ChunkingSection(min_chars=20, max_chars=4000, cosine_threshold=0.48),
        EmbeddingSection(),
    )
    assert len(result.chunks) == 2
    assert result.chunks[0].text == text[: sentences[1].end]
    assert result.chunks[1].text == sentences[2].text


@pytest.mark.unit
def test_pdf_source_rejects_wrong_project_lineage() -> None:
    manifest = _manifest()
    paper = manifest.papers[0]
    with pytest.raises(ValueError, match="lineage"):
        pdf_sources(
            manifest,
            (
                {
                    "lineage": {"projectId": "wrong"},
                    "sourceSha256": paper.sha256,
                    "referenceText": "Some text.",
                },
            ),
        )
