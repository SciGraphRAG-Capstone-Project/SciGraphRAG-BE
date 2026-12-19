"""Run the original SciGraph K0-K8 on verified Project PDF text."""

from __future__ import annotations

import json
from hashlib import sha256
from pathlib import Path
from typing import Any

from scigraph.build import build
from scigraph.config import Config
from scigraph.embed.encoder import Encoder
from scigraph.io.artifact import Artifact, load_artifact
from scigraph.llm.ollama_client import Transport
from scigraph.predicate_keys import KeyRunner
from scigraphrag.application.dto.graph_build_message import GraphBuildManifest
from scigraphrag.bootstrap.model_provider_config import ModelProviderSettings
from scigraphrag.infrastructure.model_providers.openai_compatible import (
    OpenAICompatibleEmbeddingProvider,
)
from scigraphrag.pipeline.graph.research_models import ProductEncoder, product_transport
from scigraphrag.pipeline.graph.research_sources import pdf_sources
from scigraphrag.pipeline.source.artifact import JsonObject


def build_pdf_with_scigraph(
    manifest: GraphBuildManifest,
    parse_artifacts: tuple[JsonObject, ...],
    output_dir: Path,
    *,
    ollama_url: str = "",
    encoder: Encoder | None = None,
    transport: Transport | None = None,
    key_runner: KeyRunner | None = None,
    lemmatizer: Any = None,
    models: ModelProviderSettings | None = None,
    cache_root: Path | None = None,
) -> Artifact:
    """Change K1's source only; K2-K8 execute from the pinned research package."""
    pins = manifest.scientificConfig
    if pins.get("embedding.normalized") != "true" or pins.get("embedding.metric") != "cosine":
        raise ValueError("SciGraph requires normalized cosine vectors")
    try:
        dimension = int(pins["embedding.dimensions"])
        max_tokens = int(pins["embedding.maxInputTokens"])
    except (KeyError, ValueError) as error:
        raise ValueError("SciGraph build manifest lacks embedding pins") from error
    if models is not None and dimension != models.embedding_dimensions:
        raise ValueError("SciGraph embedding dimensions differ from the configured model")
    if models is not None:
        encoder = encoder or ProductEncoder(
            OpenAICompatibleEmbeddingProvider(
                models.embedding,
                dimensions=models.embedding_dimensions,
                timeout_seconds=models.request_timeout_seconds,
            ),
            models,
        )
        transport = transport or product_transport(models)
    output_dir = output_dir.resolve()
    config = Config.model_validate(
        {
            "run": {"run_id": str(manifest.buildId), "output_dir": str(output_dir)},
            "data": {"dataset": "hotpotqa", "path": "product-pdf", "shared_kg": True},
            "llm": {
                "provider": models.llm.provider if models else "ollama",
                "base_url": models.llm.base_url if models else ollama_url,
                "model": pins["llm.model"],
                "cache_dir": str(llm_cache_directory(manifest, output_dir, cache_root)),
            },
            "embedding": {
                "model": pins["embedding.model"],
                "revision": pins["embedding.revision"],
                "normalize": True,
                "max_tokens": max_tokens,
            },
            "spacy": {"model": "en_core_web_sm", "version": "3.7.1"},
            "claims": {"lemmatizer": "spacy" if key_runner is None else "spacy_docker"},
        }
    )
    loaded = pdf_sources(manifest, parse_artifacts)
    outcome = build(
        config,
        force=False,
        encoder=encoder,
        transport=transport,
        key_runner=key_runner,
        lemmatizer=lemmatizer,
        source_loader=lambda: loaded,
    )
    if outcome.skipped:
        try:
            return load_artifact(outcome.output_dir)
        except Exception:
            # A partial or invalid artifact is not a safe checkpoint.
            outcome = build(
                config,
                force=True,
                encoder=encoder,
                transport=transport,
                key_runner=key_runner,
                lemmatizer=lemmatizer,
                source_loader=lambda: loaded,
            )
    if not outcome.ok:
        head = "; ".join(str(item) for item in outcome.issues[:5])
        raise ValueError(f"SciGraph K8 V01-V14 validation failed: {head}")
    return load_artifact(outcome.output_dir)


def llm_cache_directory(
    manifest: GraphBuildManifest, output_dir: Path, cache_root: Path | None
) -> Path:
    if cache_root is None:
        return output_dir.parent / "llm-cache"
    configuration = json.dumps(
        {
            "pipelineConfigId": manifest.pipelineConfigId,
            "scientificConfig": manifest.scientificConfig,
        },
        sort_keys=True,
        separators=(",", ":"),
    ).encode("utf-8")
    fingerprint = sha256(configuration).hexdigest()
    return cache_root / str(manifest.projectId) / fingerprint
