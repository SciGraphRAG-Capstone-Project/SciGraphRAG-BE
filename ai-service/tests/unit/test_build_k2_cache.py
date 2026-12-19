"""K2 vector reuse must require an exact build input and intact cache file."""

import numpy as np

from scigraph.build import _sentence_vectors
from scigraph.models import Sentence


class CountingEncoder:
    dimension = 2

    def __init__(self) -> None:
        self.calls = 0

    def encode(self, texts: list[str]) -> np.ndarray:
        self.calls += 1
        return np.ones((len(texts), self.dimension), dtype=np.float32)


def test_k2_vectors_are_reused_only_for_matching_inputs(tmp_path) -> None:
    encoder = CountingEncoder()
    sentences = [
        Sentence(
            sentence_id="sentence-1", source_id="source-1", index=0, start=0, end=5, text="hello"
        )
    ]

    first = _sentence_vectors(tmp_path, "config-a", "passages-a", sentences, encoder, cache=True)
    second = _sentence_vectors(tmp_path, "config-a", "passages-a", sentences, encoder, cache=True)
    assert encoder.calls == 1
    np.testing.assert_array_equal(first, second)

    _sentence_vectors(tmp_path, "config-b", "passages-a", sentences, encoder, cache=True)
    assert encoder.calls == 2

    (tmp_path / "k2-sentence-vectors.npy").write_bytes(b"invalid")
    _sentence_vectors(tmp_path, "config-b", "passages-a", sentences, encoder, cache=True)
    assert encoder.calls == 3
