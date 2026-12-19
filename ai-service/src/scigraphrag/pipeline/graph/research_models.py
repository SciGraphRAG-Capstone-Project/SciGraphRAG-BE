"""Use the configured product models behind the SciGraph model interfaces."""

from __future__ import annotations

from typing import Any

import httpx
import numpy as np

from scigraph.llm.ollama_client import TransientLLMError, Transport
from scigraph.text.sentences import byte_bounded_spans
from scigraphrag.bootstrap.model_provider_config import ModelProviderSettings
from scigraphrag.infrastructure.model_providers.openai_compatible import (
    OpenAICompatibleEmbeddingProvider,
)


class ProductEncoder:
    def __init__(self, provider: OpenAICompatibleEmbeddingProvider, models: ModelProviderSettings):
        self.provider = provider
        self.model_id = models.embedding.model
        self.revision = models.embedding.revision
        self.dimension = models.embedding_dimensions
        self.max_input_bytes = models.embedding_max_input_tokens - 2
        if self.max_input_bytes < 4:
            raise ValueError("embedding input token limit is too small")

    def encode(self, texts: list[str]) -> np.ndarray:
        if not texts:
            return np.zeros((0, self.dimension), dtype=np.float32)
        windows: list[str] = []
        owners: list[int] = []
        for owner, value in enumerate(texts):
            spans = (
                [(0, len(value))]
                if len(value.encode("utf-8")) <= self.max_input_bytes
                else byte_bounded_spans(value, self.max_input_bytes)
            )
            if not spans:
                raise ValueError("embedding input must contain non-empty text")
            for start, end in spans:
                windows.append(value[start:end])
                owners.append(owner)
        batches = (windows[index : index + 64] for index in range(0, len(windows), 64))
        vectors = [
            np.asarray(self.provider.embed(tuple(batch)).vectors, dtype=np.float32)
            for batch in batches
        ]
        expanded = np.concatenate(vectors)
        result = np.zeros((len(texts), self.dimension), dtype=np.float32)
        counts = np.zeros(len(texts), dtype=np.int32)
        for owner, vector in zip(owners, expanded, strict=True):
            result[owner] += vector
            counts[owner] += 1
        result /= counts[:, None]
        norms = np.linalg.norm(result, axis=1, keepdims=True)
        if np.any(norms == 0):
            raise ValueError("embedding provider returned a zero vector")
        return result / norms

    def count_tokens(self, texts: list[str]) -> list[int]:
        # A byte is a conservative upper bound for a UTF-8 tokenizer token.
        return [len(text.encode("utf-8")) + 2 for text in texts]


def product_transport(
    models: ModelProviderSettings, client: httpx.Client | None = None
) -> Transport:
    """Translate SciGraph's chat payload to the hosted chat-completions API."""
    client = client or httpx.Client(
        base_url=models.llm.base_url,
        headers={"Authorization": f"Bearer {models.llm.api_key}"},
    )

    def send(payload: dict[str, Any], timeout: float) -> dict[str, Any]:
        body: dict[str, Any] = {
            "model": models.llm.model,
            "messages": payload["messages"],
            "max_completion_tokens": models.llm_max_output_tokens,
        }
        if payload.get("format") == "json":
            body["response_format"] = {"type": "json_object"}
        if models.llm.reasoning_effort is not None:
            body["reasoning_effort"] = models.llm.reasoning_effort
        try:
            response = client.post(
                "/chat/completions",
                json=body,
                headers={"Authorization": f"Bearer {models.llm.api_key}"},
                timeout=timeout,
            )
            response.raise_for_status()
            value = response.json()
            content = value["choices"][0]["message"]["content"]
            if not isinstance(content, str) or not content.strip():
                raise ValueError("empty model response")
            usage = value.get("usage") or {}
            return {
                "message": {"content": content},
                "prompt_eval_count": usage.get("prompt_tokens", 0),
                "eval_count": usage.get("completion_tokens", 0),
                "done_reason": value["choices"][0].get("finish_reason"),
            }
        except (httpx.HTTPError, ValueError, KeyError, IndexError) as exc:
            raise TransientLLMError(f"hosted model call failed: {type(exc).__name__}") from exc

    return send
