"""Configuration loading, defaults and config_hash (spec sections 3 and K0)."""

from __future__ import annotations

import hashlib
import json
from pathlib import Path
from typing import Any, Literal

import yaml
from pydantic import BaseModel, ConfigDict, Field, model_validator


class _Section(BaseModel):
    model_config = ConfigDict(extra="forbid")


class RunSection(_Section):
    run_id: str | None = None
    output_dir: str = "artifacts/{run_id}"
    namespace: str = "scigraph"


class DataSection(_Section):
    dataset: Literal["2wiki", "musique", "hotpotqa"] = "2wiki"
    path: str = "data/2wikimultihopqa/raw/dev.json"
    start_index: int = Field(default=0, ge=0)
    limit: int | None = Field(default=None, gt=0)
    shared_kg: bool = True
    # M29a (D-M29a-1): keep only the records whose id is in split_file[split] (e.g. the dev list
    # of splits/2wiki1000.json); start_index and limit then count the kept records.
    split_file: str | None = None
    split: str = "dev"


class LLMSection(_Section):
    provider: Literal["ollama", "openai", "cloudflare-workers-ai"] = "ollama"
    base_url: str = "http://localhost:11434"
    model: str = "qwen3.5:9b"
    temperature: float = 0
    seed: int = 42
    num_ctx: int = 8192
    timeout_s: float = 180
    max_retries_invalid_json: int = Field(default=1, ge=0)
    concurrency: int = Field(default=4, ge=1)
    cache_dir: str = "artifacts/_llm_cache"
    # Not in the spec table: Qwen3.5 is a reasoning model; see docs/DECISIONS.md (D-LLM-1).
    think: bool = False


class EmbeddingSection(_Section):
    model: str = "BAAI/bge-base-en-v1.5"
    revision: str = "a5beb1e3e68b9ab74eb54cfd186867f64f240e1a"
    device: str = "cpu"
    batch_size: int = Field(default=64, ge=1)
    normalize: bool = True
    max_tokens: int = Field(default=512, ge=8)


class SpacySection(_Section):
    """spaCy model for predicate_key (K6). K0 stops when ``version`` is null or differs from the
    installed model (in the Docker image for ``claims.lemmatizer: spacy_docker``, D-ENV-1)."""

    model: str = "en_core_web_sm"
    version: str | None = None


# C1-C3 were removed (D-K2-5). Their keys may still appear, always disabled, in the run_config.json
# of artifacts built before the removal; they are dropped on load so those artifacts stay readable.
_LEGACY_CHUNKING_KEYS = (
    "c1_per_doc_threshold",
    "c2_first_sentence_prefix",
    "c2_context_prefix",
    "c3_sentence_overlap",
)


class ChunkingSection(_Section):
    """K2 semantic chunking, the only method (K2.2, D-K2-6): adjacent-sentence cosine with a fixed
    threshold. 0.48 = tau_p25 rounded (D-K2-6)."""

    min_chars: int = Field(default=220, ge=0)
    max_chars: int = Field(default=4000, ge=1)
    cosine_threshold: float = 0.48

    @model_validator(mode="before")
    @classmethod
    def _drop_disabled_legacy_keys(cls, data: Any) -> Any:
        if not isinstance(data, dict):
            return data
        data = dict(data)
        # E1 (D-E1-3) added ``mode`` and ``fixed_tokens``; both were removed (D-K2-6). A run_config
        # written in between always has them; only ``mode: semantic`` is still buildable.
        if "mode" in data:
            mode = data.pop("mode")
            if mode != "semantic":
                raise ValueError(
                    f"chunking.mode = {mode!r}, but only semantic chunking is supported; "
                    "paragraph / sentence / fixed_tokens were removed (D-K2-6)"
                )
        data.pop("fixed_tokens", None)
        for key in _LEGACY_CHUNKING_KEYS:
            if key not in data:
                continue
            value = data.pop(key)
            if isinstance(value, dict) and value.get("enabled"):
                raise ValueError(
                    f"chunking.{key} is enabled, but C1-C3 were removed (D-K2-5); "
                    "only pure semantic chunking is supported"
                )
        return data


class NERSection(_Section):
    prompt_version: str = "k3_ner_v2"  # final Offline o1c (D-FIN-5); k3_ner_v3 = O1.1, not used


class OpenIESection(_Section):
    prompt_version: str = "k4_openie_v4"  # final Offline o1c (D-FIN-5); k4_openie_v5 = O2, not used
    max_antecedent_candidates: int = Field(default=5, ge=0)  # nearest earlier names (K4.1)
    include_first_name: bool = True  # also offer the first name of the page as a1 (E8, 25/11)


class ResolutionSection(_Section):
    short_name_rule: bool = True  # SHORT_NAME (K5.4)
    title_alias: bool = True  # K5.4b, O1.2: page title as alias of an existing entity
    synonym_name_filters: bool = True  # K5.5, O3: value_like and number_mismatch filters
    demonym_alias: bool = False  # O4, off by default; not implemented (docs/DECISIONS.md D-O1-6)
    # K5.4c (M29d, D-M29d-1): names of a second K3 prompt, read from the LLM cache only (no call,
    # never given to K4), become aliases of the one old entity they contain in the same chunk.
    title_name_alias: bool = False
    title_name_alias_prompt: str = "k3_ner_v3"
    synonym_top_k: int = Field(default=10, ge=1)
    synonym_min_cos: float = 0.85  # O3 (0.80 before 27/11/2026)


class ClaimsSection(_Section):
    # Not in the spec table (docs/DECISIONS.md D-ENV-1, D-K7-1): spacy_docker runs spaCy in a Linux
    # container; spacy runs it in this process; lookup is a fallback, not for main experiments.
    lemmatizer: Literal["spacy_docker", "spacy", "lookup"] = "spacy_docker"
    docker_image: str = "scigraph-spacy:3.7.5-sm3.7.1"


class ProfileSection(_Section):
    max_facts: int = Field(default=3, ge=0)


class VectorsSection(_Section):
    chunk_embed_mode: Literal["truncate", "window_mean"] = "truncate"


class Neo4jSection(_Section):
    uri: str = "bolt://localhost:7687"
    user_env: str = "NEO4J_USER"
    password_env: str = "NEO4J_PASSWORD"
    database: str = "neo4j"
    batch_size: int = Field(default=1000, ge=1)


class Config(_Section):
    run: RunSection = Field(default_factory=RunSection)
    data: DataSection = Field(default_factory=DataSection)
    llm: LLMSection = Field(default_factory=LLMSection)
    embedding: EmbeddingSection = Field(default_factory=EmbeddingSection)
    spacy: SpacySection = Field(default_factory=SpacySection)
    chunking: ChunkingSection = Field(default_factory=ChunkingSection)
    ner: NERSection = Field(default_factory=NERSection)
    openie: OpenIESection = Field(default_factory=OpenIESection)
    resolution: ResolutionSection = Field(default_factory=ResolutionSection)
    claims: ClaimsSection = Field(default_factory=ClaimsSection)
    profile: ProfileSection = Field(default_factory=ProfileSection)
    vectors: VectorsSection = Field(default_factory=VectorsSection)
    neo4j: Neo4jSection = Field(default_factory=Neo4jSection)

    def as_dict(self) -> dict[str, Any]:
        return self.model_dump(mode="json")


def config_hash(config: Config) -> str:
    """sha256(json.dumps(config, sort_keys=True)) over the loaded config with defaults."""
    return hashlib.sha256(json.dumps(config.as_dict(), sort_keys=True).encode("utf-8")).hexdigest()


REPO_ROOT = Path(__file__).resolve().parents[2]


def resolve_resource(path: str | Path) -> Path:
    """A relative resource path (prompts) is looked up in the CWD, then the repo root."""
    candidate = Path(path)
    if candidate.is_absolute() or candidate.exists():
        return candidate
    fallback = REPO_ROOT / candidate
    return fallback if fallback.exists() else candidate


def resolve_run_id(config: Config) -> str:
    return config.run.run_id or "run-" + config_hash(config)[:12]


def resolve_output_dir(config: Config) -> Path:
    return Path(config.run.output_dir.format(run_id=resolve_run_id(config)))


def load_config(path: Path | None, overrides: dict[str, Any] | None = None) -> Config:
    """Read YAML, apply dotted-key overrides, fill defaults and validate."""
    raw: dict[str, Any] = {}
    if path is not None:
        loaded = yaml.safe_load(path.read_text(encoding="utf-8"))
        if loaded is not None:
            if not isinstance(loaded, dict):
                raise ValueError(f"Config file must contain a mapping: {path}")
            raw = loaded
    for dotted, value in (overrides or {}).items():
        _set_dotted(raw, dotted, value)
    return Config.model_validate(raw)


def _set_dotted(target: dict[str, Any], dotted: str, value: Any) -> None:
    keys = dotted.split(".")
    cursor = target
    for key in keys[:-1]:
        nested = cursor.get(key)
        if not isinstance(nested, dict):
            nested = {}
            cursor[key] = nested
        cursor = nested
    cursor[keys[-1]] = value
