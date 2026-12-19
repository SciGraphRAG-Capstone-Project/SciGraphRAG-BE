"""Hosted model adapters keep SciGraph's call and vector interfaces."""

from __future__ import annotations

import json
from dataclasses import replace
from typing import Any

import httpx
import numpy as np
import pytest

from scigraphrag.application.ports.outbound.model_provider import EmbeddingResult
from scigraphrag.bootstrap.model_provider_config import ModelEndpointSettings, ModelProviderSettings
from scigraphrag.pipeline.graph.research_models import ProductEncoder, product_transport


def _models() -> ModelProviderSettings:
    return ModelProviderSettings(
        pipeline_config_id="scigraph-v3-full-openai-test",
        llm=ModelEndpointSettings(
            "openai", "https://example.test/v1", "secret", "product-llm", "1"
        ),
        embedding=ModelEndpointSettings(
            "openai", "https://example.test/v1", "secret", "product-embedding", "1"
        ),
        embedding_dimensions=1536,
        embedding_normalized=True,
        embedding_metric="cosine",
        embedding_pooling="mean",
        embedding_max_input_tokens=8192,
        request_timeout_seconds=10,
        llm_max_output_tokens=4096,
    )


@pytest.mark.unit
@pytest.mark.parametrize("fmt", ["json", "text"])
def test_hosted_chat_adapter_preserves_content_and_usage(fmt: str) -> None:
    seen: list[dict[str, Any]] = []

    def respond(request: httpx.Request) -> httpx.Response:
        seen.append(json.loads(request.content))
        assert request.headers["Authorization"] == "Bearer secret"
        return httpx.Response(
            200,
            json={
                "choices": [{"message": {"content": '{"ok":true}'}, "finish_reason": "stop"}],
                "usage": {"prompt_tokens": 7, "completion_tokens": 3},
            },
        )

    client = httpx.Client(
        transport=httpx.MockTransport(respond), base_url="https://example.test/v1"
    )
    send = product_transport(_models(), client)
    result = send({"messages": [{"role": "user", "content": "hello"}], "format": fmt}, 5)

    assert result["message"]["content"] == '{"ok":true}'
    assert result["prompt_eval_count"] == 7
    assert seen[0]["model"] == "product-llm"
    assert ("response_format" in seen[0]) == (fmt == "json")


@pytest.mark.unit
def test_hosted_encoder_windows_oversized_text_before_embedding() -> None:
    models = replace(_models(), embedding_max_input_tokens=12, embedding_dimensions=2)
    seen: list[str] = []

    class Provider:
        def embed(self, texts: tuple[str, ...]) -> EmbeddingResult:
            seen.extend(texts)
            return EmbeddingResult(
                vectors=tuple((1.0, 0.0) for _ in texts),
                response_model="product-embedding",
                dimensions=2,
            )

    encoder = ProductEncoder(Provider(), models)  # type: ignore[arg-type]
    vectors = encoder.encode(["word " * 10, "short"])

    assert all(len(text.encode("utf-8")) <= 10 for text in seen)
    assert len(seen) > 2
    assert vectors.shape == (2, 2)
    assert np.allclose(vectors, np.asarray([[1.0, 0.0], [1.0, 0.0]]))


@pytest.mark.unit
def test_hosted_encoder_normalizes_vectors_and_counts_tokens_conservatively() -> None:
    class Provider:
        def embed(self, texts: tuple[str, ...]) -> EmbeddingResult:
            assert texts == ("A", "B")
            return EmbeddingResult(
                vectors=((3.0, *([0.0] * 1535)), (0.0, 4.0, *([0.0] * 1534))),
                response_model="product-embedding",
                dimensions=1536,
            )

    encoder = ProductEncoder(Provider(), _models())  # type: ignore[arg-type]
    vectors = encoder.encode(["A", "B"])
    assert vectors.shape == (2, 1536)
    assert np.allclose(np.linalg.norm(vectors, axis=1), 1.0)
    assert encoder.count_tokens(["héllo"]) == [len("héllo".encode()) + 2]
