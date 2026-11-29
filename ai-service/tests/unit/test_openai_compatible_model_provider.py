import json

import httpx
import pytest

from scigraphrag.application.ports.outbound.model_provider import (
    ChatMessage,
    PermanentModelProviderError,
    StructuredGenerationRequest,
    TransientModelProviderError,
)
from scigraphrag.bootstrap.model_provider_config import ModelEndpointSettings
from scigraphrag.infrastructure.model_providers.openai_compatible import (
    OpenAICompatibleEmbeddingProvider,
    OpenAICompatibleLlmProvider,
)


def _settings(model: str) -> ModelEndpointSettings:
    return ModelEndpointSettings(
        provider="cloudflare-workers-ai",
        base_url="https://api.cloudflare.test/client/v4/accounts/a/ai/v1",
        api_key="secret",
        model=model,
        revision="provider-managed-2026-11-26",
        reasoning_effort="low",
    )


@pytest.mark.unit
def test_generates_schema_constrained_json_without_leaking_provider_shape() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        assert request.url.path.endswith("/chat/completions")
        assert request.headers["Authorization"] == "Bearer secret"
        body = json.loads(request.content)
        assert body["model"] == "@cf/meta/llama-3.3-70b-instruct-fp8-fast"
        assert body["response_format"]["type"] == "json_schema"
        assert body["response_format"]["json_schema"] == {
            "type": "object",
            "properties": {"mentions": {"type": "array"}},
        }
        assert body["reasoning_effort"] == "low"
        assert body["max_completion_tokens"] == 100
        assert "max_tokens" not in body
        return httpx.Response(
            200,
            json={
                "model": "@cf/meta/llama-3.3-70b-instruct-fp8-fast",
                "choices": [{"message": {"content": '{"mentions": []}'}}],
            },
        )

    client = httpx.Client(
        base_url="https://api.cloudflare.test/client/v4/accounts/a/ai/v1",
        transport=httpx.MockTransport(handler),
        headers={"Authorization": "Bearer secret"},
    )
    provider = OpenAICompatibleLlmProvider(
        _settings("@cf/meta/llama-3.3-70b-instruct-fp8-fast"),
        timeout_seconds=10,
        client=client,
    )

    result = provider.generate_structured(
        StructuredGenerationRequest(
            messages=(ChatMessage(role="user", content="extract"),),
            json_schema={
                "name": "mention_extraction",
                "strict": True,
                "schema": {
                    "type": "object",
                    "properties": {"mentions": {"type": "array"}},
                },
            },
            max_output_tokens=100,
        )
    )

    assert result.value == {"mentions": []}
    assert result.response_model == "@cf/meta/llama-3.3-70b-instruct-fp8-fast"


@pytest.mark.unit
def test_validates_embedding_count_order_and_dimensions() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        assert request.url.path.endswith("/embeddings")
        return httpx.Response(
            200,
            json={
                "model": "@cf/baai/bge-base-en-v1.5",
                "data": [
                    {"index": 1, "embedding": [0.0, 1.0, 0.0]},
                    {"index": 0, "embedding": [1.0, 0.0, 0.0]},
                ],
            },
        )

    client = httpx.Client(
        base_url="https://api.cloudflare.test/client/v4/accounts/a/ai/v1",
        transport=httpx.MockTransport(handler),
    )
    provider = OpenAICompatibleEmbeddingProvider(
        _settings("@cf/baai/bge-base-en-v1.5"),
        dimensions=3,
        timeout_seconds=10,
        client=client,
    )

    result = provider.embed(("first", "second"))

    assert result.vectors == ((1.0, 0.0, 0.0), (0.0, 1.0, 0.0))
    assert result.dimensions == 3


@pytest.mark.unit
def test_rejects_embedding_dimension_drift() -> None:
    client = httpx.Client(
        base_url="https://api.cloudflare.test/client/v4/accounts/a/ai/v1",
        transport=httpx.MockTransport(
            lambda request: httpx.Response(
                200, json={"data": [{"index": 0, "embedding": [1.0, 0.0]}]}
            )
        ),
    )
    provider = OpenAICompatibleEmbeddingProvider(
        _settings("@cf/baai/bge-base-en-v1.5"),
        dimensions=3,
        timeout_seconds=10,
        client=client,
    )

    with pytest.raises(PermanentModelProviderError, match="dimension"):
        provider.embed(("text",))


@pytest.mark.unit
@pytest.mark.parametrize("status", [408, 429, 500, 503])
def test_classifies_retryable_provider_status(status: int) -> None:
    client = httpx.Client(
        base_url="https://api.cloudflare.test/client/v4/accounts/a/ai/v1",
        transport=httpx.MockTransport(lambda request: httpx.Response(status)),
    )
    provider = OpenAICompatibleEmbeddingProvider(
        _settings("@cf/baai/bge-base-en-v1.5"),
        dimensions=3,
        timeout_seconds=10,
        client=client,
    )

    with pytest.raises(TransientModelProviderError, match=str(status)):
        provider.embed(("text",))


@pytest.mark.unit
def test_llm_retries_retryable_status_and_honors_retry_after() -> None:
    attempts = 0
    sleeps: list[float] = []

    def handler(request: httpx.Request) -> httpx.Response:
        nonlocal attempts
        attempts += 1
        if attempts == 1:
            return httpx.Response(429, headers={"Retry-After": "7"})
        return httpx.Response(
            200,
            json={"choices": [{"message": {"content": '{"mentions": []}'}}]},
        )

    provider = OpenAICompatibleLlmProvider(
        _settings("test-model"),
        timeout_seconds=10,
        client=httpx.Client(
            base_url="https://provider.test",
            transport=httpx.MockTransport(handler),
        ),
        max_attempts=2,
        retry_base_seconds=0,
        sleep=sleeps.append,
    )

    result = provider.generate_structured(
        StructuredGenerationRequest(
            messages=(ChatMessage(role="user", content="extract"),),
            json_schema={"type": "object"},
            max_output_tokens=100,
        )
    )

    assert result.value == {"mentions": []}
    assert attempts == 2
    assert sleeps == [7.0]
