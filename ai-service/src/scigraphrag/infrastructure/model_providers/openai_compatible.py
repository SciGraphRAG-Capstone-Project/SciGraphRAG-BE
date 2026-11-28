"""OpenAI-compatible HTTP adapter for replaceable hosted model providers."""

import json
from collections.abc import Mapping
from typing import Any

import httpx

from scigraphrag.application.ports.outbound.model_provider import (
    EmbeddingResult,
    PermanentModelProviderError,
    StructuredGenerationRequest,
    StructuredGenerationResult,
    TransientModelProviderError,
)
from scigraphrag.bootstrap.model_provider_config import ModelEndpointSettings
from scigraphrag.pipeline.source.artifact import JsonObject


class OpenAICompatibleLlmProvider:
    def __init__(
        self,
        settings: ModelEndpointSettings,
        *,
        timeout_seconds: float,
        client: httpx.Client | None = None,
    ) -> None:
        self._settings = settings
        self._client = client or httpx.Client(
            base_url=settings.base_url,
            timeout=timeout_seconds,
            headers={"Authorization": f"Bearer {settings.api_key}"},
        )

    def generate_structured(
        self, request: StructuredGenerationRequest
    ) -> StructuredGenerationResult:
        body: JsonObject = {
            "model": self._settings.model,
            "messages": [
                {"role": message.role, "content": message.content} for message in request.messages
            ],
            "response_format": {
                "type": "json_schema",
                "json_schema": _provider_json_schema(self._settings.provider, request.json_schema),
            },
            "max_completion_tokens": request.max_output_tokens,
            "temperature": request.temperature,
            "stream": False,
        }
        if self._settings.reasoning_effort is not None:
            body["reasoning_effort"] = self._settings.reasoning_effort
        response = _post(
            self._client,
            "/chat/completions",
            body,
        )
        content = _chat_content(response)
        try:
            parsed: Any = json.loads(content)
        except json.JSONDecodeError as error:
            raise PermanentModelProviderError(
                "model provider returned non-JSON structured output"
            ) from error
        value = _json_object(parsed, "structured model output")
        return StructuredGenerationResult(
            value=value,
            raw_text=content,
            response_model=_response_model(response, self._settings.model),
        )


class OpenAICompatibleEmbeddingProvider:
    def __init__(
        self,
        settings: ModelEndpointSettings,
        *,
        dimensions: int,
        timeout_seconds: float,
        client: httpx.Client | None = None,
    ) -> None:
        self._settings = settings
        self._dimensions = dimensions
        self._client = client or httpx.Client(
            base_url=settings.base_url,
            timeout=timeout_seconds,
            headers={"Authorization": f"Bearer {settings.api_key}"},
        )

    def embed(self, texts: tuple[str, ...]) -> EmbeddingResult:
        if not texts or any(not text.strip() for text in texts):
            raise PermanentModelProviderError("embedding input must contain non-empty text")
        response = _post(
            self._client,
            "/embeddings",
            {"model": self._settings.model, "input": list(texts)},
        )
        data = response.get("data")
        if not isinstance(data, list) or len(data) != len(texts):
            raise PermanentModelProviderError("embedding response item count does not match input")
        indexed: list[tuple[int, tuple[float, ...]]] = []
        for item in data:
            if not isinstance(item, Mapping):
                raise PermanentModelProviderError("embedding response contains an invalid item")
            index = item.get("index")
            embedding = item.get("embedding")
            if not isinstance(index, int) or not isinstance(embedding, list):
                raise PermanentModelProviderError("embedding response item is missing index/vector")
            numeric_values: list[float] = []
            for value in embedding:
                if isinstance(value, bool) or not isinstance(value, int | float):
                    raise PermanentModelProviderError(
                        "embedding vector contains a non-numeric value"
                    )
                numeric_values.append(float(value))
            vector = tuple(numeric_values)
            if len(vector) != self._dimensions:
                raise PermanentModelProviderError(
                    "embedding response dimension does not match pinned configuration"
                )
            indexed.append((index, vector))
        indexed.sort(key=lambda entry: entry[0])
        if [index for index, _ in indexed] != list(range(len(texts))):
            raise PermanentModelProviderError("embedding response indexes are not contiguous")
        return EmbeddingResult(
            vectors=tuple(vector for _, vector in indexed),
            response_model=_response_model(response, self._settings.model),
            dimensions=self._dimensions,
        )


def _post(client: httpx.Client, path: str, body: JsonObject) -> JsonObject:
    try:
        response = client.post(path, json=body)
    except (httpx.TimeoutException, httpx.NetworkError) as error:
        raise TransientModelProviderError("model provider request failed transiently") from error
    if response.status_code in {408, 409, 425, 429} or response.status_code >= 500:
        raise TransientModelProviderError(
            f"model provider returned retryable HTTP {response.status_code}"
        )
    if response.is_error:
        raise PermanentModelProviderError(
            f"model provider rejected request with HTTP {response.status_code}"
        )
    try:
        value: Any = response.json()
    except ValueError as error:
        raise PermanentModelProviderError("model provider returned invalid JSON") from error
    return _json_object(value, "model provider response")


def _json_object(value: Any, label: str) -> JsonObject:
    if not isinstance(value, dict) or any(not isinstance(key, str) for key in value):
        raise PermanentModelProviderError(f"{label} must be a JSON object")
    return value


def _provider_json_schema(provider: str, schema: JsonObject) -> JsonObject:
    if provider == "cloudflare-workers-ai":
        inner = schema.get("schema")
        if isinstance(inner, dict) and all(isinstance(key, str) for key in inner):
            return inner
    return schema


def _chat_content(response: JsonObject) -> str:
    choices = response.get("choices")
    if not isinstance(choices, list) or not choices or not isinstance(choices[0], Mapping):
        raise PermanentModelProviderError("model provider response has no chat choice")
    message = choices[0].get("message")
    if not isinstance(message, Mapping) or not isinstance(message.get("content"), str):
        raise PermanentModelProviderError("model provider response has no text content")
    return str(message["content"])


def _response_model(response: JsonObject, requested_model: str) -> str:
    model = response.get("model")
    return model if isinstance(model, str) and model else requested_model
