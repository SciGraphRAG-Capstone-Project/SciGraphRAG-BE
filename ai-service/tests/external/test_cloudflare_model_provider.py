"""Opt-in live compatibility smoke for the pinned research-v1 providers."""

import os

import pytest

from scigraphrag.application.ports.outbound.model_provider import (
    ChatMessage,
    StructuredGenerationRequest,
)
from scigraphrag.bootstrap.model_provider_config import ModelProviderSettings
from scigraphrag.infrastructure.model_providers.openai_compatible import (
    OpenAICompatibleEmbeddingProvider,
    OpenAICompatibleLlmProvider,
)

pytestmark = pytest.mark.external


def _require_explicit_opt_in() -> None:
    if os.environ.get("AI_PROVIDER_EXTERNAL", "").strip() != "1":
        pytest.skip("set AI_PROVIDER_EXTERNAL=1 to call the approved provider sandbox")


def test_research_v1_cloudflare_models_are_contract_compatible() -> None:
    _require_explicit_opt_in()
    settings = ModelProviderSettings.from_environment()

    llm = OpenAICompatibleLlmProvider(
        settings.llm,
        timeout_seconds=settings.request_timeout_seconds,
    )
    generation = llm.generate_structured(
        StructuredGenerationRequest(
            messages=(
                ChatMessage(
                    role="user",
                    content='Return only a JSON object with the field "status" set to "ok".',
                ),
            ),
            json_schema={
                "name": "research_v1_smoke_result",
                "strict": True,
                "schema": {
                    "type": "object",
                    "properties": {"status": {"type": "string", "const": "ok"}},
                    "required": ["status"],
                    "additionalProperties": False,
                },
            },
            max_output_tokens=min(settings.llm_max_output_tokens, 64),
        )
    )
    assert generation.value == {"status": "ok"}

    embedding = OpenAICompatibleEmbeddingProvider(
        settings.embedding,
        dimensions=settings.embedding_dimensions,
        timeout_seconds=settings.request_timeout_seconds,
    ).embed(("scientific knowledge graph",))
    assert embedding.dimensions == settings.embedding_dimensions
    assert len(embedding.vectors) == 1
    assert len(embedding.vectors[0]) == settings.embedding_dimensions
