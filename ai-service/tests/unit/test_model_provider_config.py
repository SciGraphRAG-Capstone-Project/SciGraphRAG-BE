import pytest

from scigraphrag.bootstrap.model_provider_config import ModelProviderSettings


@pytest.fixture
def model_environment(monkeypatch: pytest.MonkeyPatch) -> None:
    values = {
        "CORE_GRAPH_PIPELINE_CONFIG_ID": "research-v1-cloudflare-llama33-2026-11",
        "CORE_GRAPH_LLM_PROVIDER": "cloudflare-workers-ai",
        "CORE_GRAPH_LLM_MODEL": "@cf/meta/llama-3.3-70b-instruct-fp8-fast",
        "CORE_GRAPH_LLM_REVISION": "provider-managed-2026-11-28",
        "CORE_GRAPH_LLM_REASONING_EFFORT": "low",
        "CORE_GRAPH_EMBEDDING_PROVIDER": "cloudflare-workers-ai",
        "CORE_GRAPH_EMBEDDING_MODEL": "@cf/baai/bge-base-en-v1.5",
        "CORE_GRAPH_EMBEDDING_REVISION": "provider-managed-2026-11-26",
        "CORE_GRAPH_EMBEDDING_DIMENSIONS": "768",
        "CORE_GRAPH_EMBEDDING_NORMALIZED": "true",
        "CORE_GRAPH_EMBEDDING_METRIC": "cosine",
        "CORE_GRAPH_EMBEDDING_POOLING": "cls",
        "CORE_GRAPH_EMBEDDING_MAX_INPUT_TOKENS": "512",
        "AI_LLM_BASE_URL": "https://api.cloudflare.com/client/v4/accounts/00000000000000000000000000000000/ai/v1",
        "AI_LLM_API_KEY": "llm-secret",
        "AI_EMBEDDING_BASE_URL": "https://api.cloudflare.com/client/v4/accounts/00000000000000000000000000000000/ai/v1",
        "AI_EMBEDDING_API_KEY": "embedding-secret",
    }
    for name, value in values.items():
        monkeypatch.setenv(name, value)


@pytest.mark.unit
def test_loads_replaceable_provider_settings_from_shared_manifest_pins(
    model_environment: None,
) -> None:
    settings = ModelProviderSettings.from_environment()

    assert settings.pipeline_config_id == "research-v1-cloudflare-llama33-2026-11"
    assert settings.llm.model == "@cf/meta/llama-3.3-70b-instruct-fp8-fast"
    assert settings.llm.reasoning_effort == "low"
    assert settings.embedding.model == "@cf/baai/bge-base-en-v1.5"
    assert settings.embedding_dimensions == 768
    assert settings.embedding_normalized is True
    assert settings.embedding_metric == "cosine"
    assert settings.embedding_pooling == "cls"
    assert settings.embedding_max_input_tokens == 512
    assert settings.llm_min_request_interval_seconds == 5.0
    assert settings.llm_request_max_attempts == 3
    assert settings.llm_retry_base_seconds == 2.0


@pytest.mark.unit
def test_rejects_insecure_provider_url(
    model_environment: None, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setenv("AI_LLM_BASE_URL", "http://api.cloudflare.test/ai/v1")

    with pytest.raises(RuntimeError, match="AI_LLM_BASE_URL must be an HTTPS URL"):
        ModelProviderSettings.from_environment()


@pytest.mark.unit
def test_requires_provider_credentials(
    model_environment: None, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.delenv("AI_EMBEDDING_API_KEY")

    with pytest.raises(RuntimeError, match="AI_EMBEDDING_API_KEY"):
        ModelProviderSettings.from_environment()


@pytest.mark.unit
def test_rejects_cloudflare_url_with_invalid_account_id(
    model_environment: None, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setenv(
        "AI_LLM_BASE_URL",
        "https://api.cloudflare.com/client/v4/accounts/not-an-account-id/ai/v1",
    )

    with pytest.raises(RuntimeError, match="32-character Account ID"):
        ModelProviderSettings.from_environment()


@pytest.mark.unit
def test_rejects_incompatible_embedding_metric(
    model_environment: None, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setenv("CORE_GRAPH_EMBEDDING_METRIC", "euclidean")

    with pytest.raises(RuntimeError, match="must be cosine"):
        ModelProviderSettings.from_environment()


@pytest.mark.unit
def test_rejects_invalid_reasoning_effort(
    model_environment: None, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setenv("CORE_GRAPH_LLM_REASONING_EFFORT", "extreme")

    with pytest.raises(RuntimeError, match="AI_LLM_REASONING_EFFORT"):
        ModelProviderSettings.from_environment()


@pytest.mark.unit
def test_rejects_invalid_llm_retry_attempt_limit(
    model_environment: None, monkeypatch: pytest.MonkeyPatch
) -> None:
    monkeypatch.setenv("AI_LLM_REQUEST_MAX_ATTEMPTS", "0")

    with pytest.raises(RuntimeError, match="AI_LLM_REQUEST_MAX_ATTEMPTS"):
        ModelProviderSettings.from_environment()
