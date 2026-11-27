"""Replaceable outbound ports for generation and embedding providers."""

from dataclasses import dataclass
from typing import Literal, Protocol

from scigraphrag.pipeline.source.artifact import JsonObject


class ModelProviderError(RuntimeError):
    """Base failure raised after provider-specific errors are translated."""


class TransientModelProviderError(ModelProviderError):
    """A retryable timeout, capacity, rate-limit, or provider failure."""


class PermanentModelProviderError(ModelProviderError):
    """A non-retryable authentication, request, or response-contract failure."""


@dataclass(frozen=True, slots=True)
class ChatMessage:
    role: Literal["system", "user", "assistant"]
    content: str


@dataclass(frozen=True, slots=True)
class StructuredGenerationRequest:
    messages: tuple[ChatMessage, ...]
    json_schema: JsonObject
    max_output_tokens: int
    temperature: float = 0.0


@dataclass(frozen=True, slots=True)
class StructuredGenerationResult:
    value: JsonObject
    raw_text: str
    response_model: str


@dataclass(frozen=True, slots=True)
class EmbeddingResult:
    vectors: tuple[tuple[float, ...], ...]
    response_model: str
    dimensions: int


class LlmProvider(Protocol):
    def generate_structured(
        self, request: StructuredGenerationRequest
    ) -> StructuredGenerationResult: ...


class EmbeddingProvider(Protocol):
    def embed(self, texts: tuple[str, ...]) -> EmbeddingResult: ...
