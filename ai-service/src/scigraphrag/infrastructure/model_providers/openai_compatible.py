"""OpenAI-compatible HTTP adapter for replaceable hosted model providers."""

import json
import logging
import random
import threading
import time
from collections.abc import Callable, Mapping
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

LOGGER = logging.getLogger(__name__)


class _RetryableModelProviderError(TransientModelProviderError):
    def __init__(self, message: str, *, retry_after_seconds: float | None = None) -> None:
        super().__init__(message)
        self.retry_after_seconds = retry_after_seconds


class OpenAICompatibleLlmProvider:
    def __init__(
        self,
        settings: ModelEndpointSettings,
        *,
        timeout_seconds: float,
        client: httpx.Client | None = None,
        min_request_interval_seconds: float = 0.0,
        max_attempts: int = 1,
        retry_base_seconds: float = 0.0,
        sleep: Callable[[float], None] = time.sleep,
        clock: Callable[[], float] = time.monotonic,
    ) -> None:
        self._settings = settings
        self._client = client or httpx.Client(
            base_url=settings.base_url,
            timeout=timeout_seconds,
            headers={"Authorization": f"Bearer {settings.api_key}"},
        )
        if min_request_interval_seconds < 0:
            raise ValueError("min_request_interval_seconds cannot be negative")
        if max_attempts < 1:
            raise ValueError("max_attempts must be positive")
        if retry_base_seconds < 0:
            raise ValueError("retry_base_seconds cannot be negative")
        self._min_request_interval_seconds = min_request_interval_seconds
        self._max_attempts = max_attempts
        self._retry_base_seconds = retry_base_seconds
        self._sleep = sleep
        self._clock = clock
        self._request_lock = threading.Lock()
        self._last_request_started: float | None = None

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
        response = self._post_with_retry("/chat/completions", body)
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

    def _post_with_retry(self, path: str, body: JsonObject) -> JsonObject:
        for attempt in range(1, self._max_attempts + 1):
            self._wait_for_request_slot()
            try:
                return _post(self._client, path, body)
            except TransientModelProviderError as error:
                if attempt >= self._max_attempts:
                    raise
                retry_after = (
                    error.retry_after_seconds
                    if isinstance(error, _RetryableModelProviderError)
                    else None
                )
                exponential = self._retry_base_seconds * (2 ** (attempt - 1))
                jitter = (
                    random.uniform(0.0, min(1.0, self._retry_base_seconds))
                    if self._retry_base_seconds
                    else 0.0
                )
                delay = max(retry_after or 0.0, exponential + jitter)
                LOGGER.warning(
                    "Retrying transient LLM provider failure attempt=%s/%s delay_seconds=%.2f",
                    attempt + 1,
                    self._max_attempts,
                    delay,
                )
                self._sleep(delay)
        raise AssertionError("unreachable provider retry loop")

    def _wait_for_request_slot(self) -> None:
        with self._request_lock:
            now = self._clock()
            if self._last_request_started is not None:
                remaining = self._min_request_interval_seconds - (now - self._last_request_started)
                if remaining > 0:
                    self._sleep(remaining)
                    now = self._clock()
            self._last_request_started = now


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
        raise _RetryableModelProviderError(
            f"model provider returned retryable HTTP {response.status_code}",
            retry_after_seconds=_retry_after_seconds(response),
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


def _retry_after_seconds(response: httpx.Response) -> float | None:
    value = response.headers.get("Retry-After", "").strip()
    if not value:
        return None
    try:
        seconds = float(value)
    except ValueError:
        return None
    return max(0.0, seconds)
