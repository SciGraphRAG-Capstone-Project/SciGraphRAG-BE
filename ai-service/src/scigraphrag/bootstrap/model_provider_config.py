"""Validated, provider-neutral model runtime configuration."""

import os
import re
from dataclasses import dataclass
from urllib.parse import urlparse


@dataclass(frozen=True, slots=True)
class ModelEndpointSettings:
    provider: str
    base_url: str
    api_key: str
    model: str
    revision: str
    reasoning_effort: str | None = None


@dataclass(frozen=True, slots=True)
class ModelProviderSettings:
    pipeline_config_id: str
    llm: ModelEndpointSettings
    embedding: ModelEndpointSettings
    embedding_dimensions: int
    embedding_normalized: bool
    embedding_metric: str
    embedding_pooling: str
    embedding_max_input_tokens: int
    request_timeout_seconds: float
    llm_max_output_tokens: int
    llm_min_request_interval_seconds: float = 5.0
    llm_request_max_attempts: int = 3
    llm_retry_base_seconds: float = 2.0

    @classmethod
    def from_environment(cls) -> "ModelProviderSettings":
        llm = ModelEndpointSettings(
            provider=_required_one("AI_LLM_PROVIDER", "CORE_GRAPH_LLM_PROVIDER"),
            base_url=_https_url("AI_LLM_BASE_URL"),
            api_key=_required("AI_LLM_API_KEY"),
            model=_required_one("AI_LLM_MODEL", "CORE_GRAPH_LLM_MODEL"),
            revision=_required_one("AI_LLM_REVISION", "CORE_GRAPH_LLM_REVISION"),
            reasoning_effort=_reasoning_effort(),
        )
        embedding = ModelEndpointSettings(
            provider=_required_one("AI_EMBEDDING_PROVIDER", "CORE_GRAPH_EMBEDDING_PROVIDER"),
            base_url=_https_url("AI_EMBEDDING_BASE_URL"),
            api_key=_required("AI_EMBEDDING_API_KEY"),
            model=_required_one("AI_EMBEDDING_MODEL", "CORE_GRAPH_EMBEDDING_MODEL"),
            revision=_required_one("AI_EMBEDDING_REVISION", "CORE_GRAPH_EMBEDDING_REVISION"),
        )
        _validate_provider_endpoint("AI_LLM_BASE_URL", llm)
        _validate_provider_endpoint("AI_EMBEDDING_BASE_URL", embedding)
        metric = _required_one("AI_EMBEDDING_METRIC", "CORE_GRAPH_EMBEDDING_METRIC").lower()
        if metric != "cosine":
            raise RuntimeError("AI_EMBEDDING_METRIC must be cosine")
        pooling = _required_one("AI_EMBEDDING_POOLING", "CORE_GRAPH_EMBEDDING_POOLING").lower()
        if pooling not in {"cls", "mean"}:
            raise RuntimeError("AI_EMBEDDING_POOLING must be cls or mean")
        return cls(
            pipeline_config_id=_required_one(
                "AI_PIPELINE_CONFIG_ID", "CORE_GRAPH_PIPELINE_CONFIG_ID"
            ),
            llm=llm,
            embedding=embedding,
            embedding_dimensions=_positive_int_one(
                "AI_EMBEDDING_DIMENSIONS", "CORE_GRAPH_EMBEDDING_DIMENSIONS"
            ),
            embedding_normalized=_boolean_one(
                "AI_EMBEDDING_NORMALIZED", "CORE_GRAPH_EMBEDDING_NORMALIZED"
            ),
            embedding_metric=metric,
            embedding_pooling=pooling,
            embedding_max_input_tokens=_positive_int_one(
                "AI_EMBEDDING_MAX_INPUT_TOKENS",
                "CORE_GRAPH_EMBEDDING_MAX_INPUT_TOKENS",
            ),
            request_timeout_seconds=_bounded_float(
                "AI_MODEL_REQUEST_TIMEOUT_SECONDS", default=60.0, minimum=1.0, maximum=300.0
            ),
            llm_max_output_tokens=_positive_int("AI_LLM_MAX_OUTPUT_TOKENS", default=4096),
            llm_min_request_interval_seconds=_bounded_float(
                "AI_LLM_MIN_REQUEST_INTERVAL_SECONDS",
                default=5.0,
                minimum=0.0,
                maximum=60.0,
            ),
            llm_request_max_attempts=_bounded_int(
                "AI_LLM_REQUEST_MAX_ATTEMPTS", default=3, minimum=1, maximum=10
            ),
            llm_retry_base_seconds=_bounded_float(
                "AI_LLM_RETRY_BASE_SECONDS",
                default=2.0,
                minimum=0.0,
                maximum=60.0,
            ),
        )


def _required(name: str) -> str:
    value = os.environ.get(name, "").strip()
    if not value:
        raise RuntimeError(f"Required model provider configuration is missing: {name}")
    return value


def _required_one(primary: str, fallback: str) -> str:
    value = os.environ.get(primary, "").strip() or os.environ.get(fallback, "").strip()
    if not value:
        raise RuntimeError(
            f"Required model provider configuration is missing: {primary} or {fallback}"
        )
    return value


def _https_url(name: str) -> str:
    value = _required(name).rstrip("/")
    parsed = urlparse(value)
    if parsed.scheme != "https" or not parsed.netloc or parsed.username or parsed.password:
        raise RuntimeError(f"{name} must be an HTTPS URL without embedded credentials")
    return value


def _validate_provider_endpoint(name: str, settings: ModelEndpointSettings) -> None:
    if settings.provider != "cloudflare-workers-ai":
        return
    parsed = urlparse(settings.base_url)
    match = re.fullmatch(r"/client/v4/accounts/([0-9a-fA-F]{32})/ai/v1", parsed.path)
    if parsed.netloc != "api.cloudflare.com" or match is None:
        raise RuntimeError(
            f"{name} must use the Cloudflare Workers AI base URL with a 32-character "
            "Account ID: https://api.cloudflare.com/client/v4/accounts/<ACCOUNT_ID>/ai/v1"
        )


def _positive_int(name: str, *, default: int | None = None) -> int:
    raw = os.environ.get(name, "").strip()
    if not raw and default is not None:
        return default
    try:
        value = int(raw)
    except ValueError as error:
        raise RuntimeError(f"{name} must be a positive integer") from error
    if value <= 0:
        raise RuntimeError(f"{name} must be a positive integer")
    return value


def _positive_int_one(primary: str, fallback: str) -> int:
    raw = os.environ.get(primary, "").strip() or os.environ.get(fallback, "").strip()
    if not raw:
        raise RuntimeError(
            f"Required model provider configuration is missing: {primary} or {fallback}"
        )
    try:
        value = int(raw)
    except ValueError as error:
        raise RuntimeError(f"{primary} must be a positive integer") from error
    if value <= 0:
        raise RuntimeError(f"{primary} must be a positive integer")
    return value


def _boolean_one(primary: str, fallback: str) -> bool:
    raw = (os.environ.get(primary, "").strip() or os.environ.get(fallback, "").strip()).lower()
    if raw not in {"true", "false"}:
        raise RuntimeError(f"{primary} must be true or false")
    return raw == "true"


def _bounded_float(name: str, *, default: float, minimum: float, maximum: float) -> float:
    raw = os.environ.get(name, str(default)).strip()
    try:
        value = float(raw)
    except ValueError as error:
        raise RuntimeError(f"{name} must be a number") from error
    if not minimum <= value <= maximum:
        raise RuntimeError(f"{name} must be between {minimum} and {maximum}")
    return value


def _bounded_int(name: str, *, default: int, minimum: int, maximum: int) -> int:
    raw = os.environ.get(name, str(default)).strip()
    try:
        value = int(raw)
    except ValueError as error:
        raise RuntimeError(f"{name} must be an integer") from error
    if not minimum <= value <= maximum:
        raise RuntimeError(f"{name} must be between {minimum} and {maximum}")
    return value


def _reasoning_effort() -> str | None:
    value = _required_one("AI_LLM_REASONING_EFFORT", "CORE_GRAPH_LLM_REASONING_EFFORT").lower()
    if value == "none":
        return None
    if value not in {"low", "medium", "xhigh"}:
        raise RuntimeError("AI_LLM_REASONING_EFFORT must be none, low, medium, or xhigh")
    return value
