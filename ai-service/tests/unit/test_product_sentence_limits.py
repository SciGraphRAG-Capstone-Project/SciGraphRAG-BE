"""Product PDF sentence inputs remain bounded and point into the original source."""

from hashlib import sha256

import pytest

from scigraph.models import Source
from scigraph.text.chunking import split_corpus_sentences


@pytest.mark.unit
def test_product_pdf_sentences_bound_long_tables_and_ignore_separator_lines() -> None:
    text = "Result: " + "12.34 " * 100 + "\n|" + "-" * 600 + "|\nConclusion."
    source = Source(
        source_id="paper-1",
        dataset="pdf",
        title="Test paper",
        text=text,
        text_sha256=sha256(text.encode()).hexdigest(),
        record_ids=["paper-1"],
    )
    sentences = split_corpus_sentences([source], max_sentence_bytes=62)

    assert sentences
    assert all(
        sentence.text == source.text[sentence.start : sentence.end] for sentence in sentences
    )
    assert all(len(sentence.text.encode("utf-8")) <= 62 for sentence in sentences)
    assert all(not sentence.text.startswith("|-") for sentence in sentences)
    assert [sentence.index for sentence in sentences] == list(range(len(sentences)))
    assert sentences[-1].text == "Conclusion."


@pytest.mark.unit
def test_product_pdf_sentence_limit_handles_unicode_and_unbroken_text() -> None:
    text = "ViệtNam" * 20
    source = Source(
        source_id="paper-2",
        dataset="pdf",
        title="Test paper",
        text=text,
        text_sha256=sha256(text.encode()).hexdigest(),
        record_ids=["paper-2"],
    )
    sentences = split_corpus_sentences([source], max_sentence_bytes=20)

    assert len(sentences) > 1
    assert "".join(sentence.text for sentence in sentences) == text
    assert all(len(sentence.text.encode("utf-8")) <= 20 for sentence in sentences)
