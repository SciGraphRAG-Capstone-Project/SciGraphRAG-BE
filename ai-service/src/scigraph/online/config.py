"""Q0: Online configuration, prompt hashes and run_config.json (spec 02).

Only two SciGraph variants exist since 23/11/2026 (spec 00 0.2): ``sg_triple`` (the proposed method
and the default since 26/11/2026) and ``sg_node`` (the control); they differ only in the Q4 seed
function. Removed keys stop the run (``extra="forbid"``)."""

from __future__ import annotations

import hashlib
import json
import subprocess
from pathlib import Path
from typing import Any, Literal

import yaml
from pydantic import BaseModel, ConfigDict, Field, ValidationError

from scigraph.config import REPO_ROOT, LLMSection, Neo4jSection, _set_dotted, resolve_resource
from scigraph.ids import sha256_bytes

PLAN_TYPES: tuple[str, ...] = ("LINEAR", "PARALLEL_COMPARE", "VERIFY", "CONVERGING")
VARIANTS: tuple[str, ...] = ("sg_triple", "sg_node")


class OnlineStop(Exception):
    """A Q0-Q1 failure: stops the whole run (spec 02, Q9.2)."""

    def __init__(self, code: str, message: str) -> None:
        self.code = code
        self.message = message
        super().__init__(f"ERROR {code}: {message}")


class _Section(BaseModel):
    model_config = ConfigDict(extra="forbid")


class RunSection(_Section):
    run_id: str | None = None
    output_dir: str = "runs/{run_id}"
    variant: Literal["sg_node", "sg_triple"] = "sg_triple"  # proposed method (spec 00, 26/11)
    checkpoint_every: int = Field(default=1, ge=1)


class OnlineLLMSection(LLMSection):
    num_ctx: int = 32768  # as PathRAG: its answer prompts use 19-26k tokens (spec 00, 27/11)


class KGSection(_Section):
    artifact_dirs: list[str] = Field(default_factory=list)
    vector_backend: Literal["neo4j", "memory"] = "neo4j"


class DataSection(_Section):
    questions: str = ""
    start_index: int = Field(default=0, ge=0)
    limit: int | None = Field(default=None, gt=0)
    split_file: str | None = None
    split: Literal["dev", "test"] | None = None  # which list of split_file to run (spec 08 §1)


class EmbeddingSection(_Section):
    model: str = "BAAI/bge-base-en-v1.5"
    revision: str = "a5beb1e3e68b9ab74eb54cfd186867f64f240e1a"
    query_instruction: str = "Represent this sentence for searching relevant passages: "
    device: str = "cpu"
    normalize: bool = True
    batch_size: int = Field(default=64, ge=1)


class PlanStepsSection(_Section):
    LINEAR: tuple[int, int] = (1, 4)  # spec 03, 27/11/2026 (was 2-3)
    VERIFY: tuple[int, int] = (1, 3)
    PARALLEL_COMPARE_per_branch: tuple[int, int] = (1, 2)
    CONVERGING_per_branch: tuple[int, int] = (1, 2)


class PlanSection(_Section):
    prompt_version: str = "q2_plan_v2"
    repair_prompt_version: str = "q3_repair_v1"
    max_repair_calls: int = Field(default=1, ge=0)
    steps: PlanStepsSection = Field(default_factory=PlanStepsSection)
    enabled_types: list[Literal["LINEAR", "PARALLEL_COMPARE", "VERIFY", "CONVERGING"]] = Field(
        default_factory=lambda: list(PLAN_TYPES)
    )


class LinkingSection(_Section):
    name_ann_k: int = Field(default=10, ge=1)
    ann_overfetch: int = Field(default=5, ge=1)
    w_cos: float = 0.7
    w_jw: float = 0.3
    w_alias: float = 0.1
    s_min: float = 0.75
    short_mention_len: int = 4
    abstain_margin: float = 0.02
    triple_max_seeds: int = Field(default=2, ge=1)  # sg_triple only (spec 04b)


class AnnSection(_Section):
    top_k: int = Field(default=10, ge=1)
    overfetch: int = Field(default=5, ge=1)


class TraverseSection(_Section):
    tau_rel: float = 0.55
    max_edges_per_node: int = Field(default=20, ge=1)
    max_partial_paths: int = Field(default=200, ge=1)
    max_synonym_per_path: int = Field(default=1, ge=0)
    synonym_min_weight: float = 0.85  # spec 09 F3: weaker SYNONYM_OF edges are not walked


class ScoringSection(_Section):
    w_flow: float = 0.30
    w_semantic: float = 0.55
    w_chunk: float = 0.15  # cosine question - chunk holding the evidence (spec 05 Q7.1)


class Q8bSection(_Section):
    """Spec 10 (M31): ask Qwen once more when Q8 answers "unknown". Off by default: with
    ``enabled = false`` the run is identical to the configuration of tag ``final-2wiki``."""

    enabled: bool = False
    prompt_version: str = "q8_answer_v6"  # closed questions; open ones use "<version>_open"
    max_queries: int = Field(default=3, ge=1)
    entity_top_k: int = Field(default=10, ge=1)
    claim_ann_k: int = Field(default=20, ge=1)
    claim_top_k: int = Field(default=12, ge=1)
    max_extra_passages: int = Field(default=6, ge=0)
    max_extra_chars: int = Field(default=8000, ge=0)


class AnswerSection(_Section):
    prompt_version: str = "q8_answer_v4"  # spec 06b section 9 (v3, v2 kept, not used)
    product_long_form: bool = False
    top_k_paths: int = Field(default=30, ge=1)  # spec 09 F6 (was 15)
    max_chunks: int = Field(default=16, ge=0)  # passages since spec 06b (name kept); 09 F1
    chunk_char_budget: int = Field(default=24000, ge=0)  # total passage characters; 09 F1
    evidence_max_chars: int = Field(default=300, ge=1)  # 09 F2: longer evidence is cut
    passage_max_chars: int = Field(default=2000, ge=1)  # A: whole Source when not longer
    seed_passages_per_seed: int = Field(default=2, ge=0)  # C: passages at most per seed
    entity_pages_per_node: int = Field(default=1, ge=0)  # 09 F7: pages of a required-path node
    overflow_margin_tokens: int = Field(default=512, ge=0)
    q8b: Q8bSection = Field(default_factory=Q8bSection)  # spec 10 (M31)


class OnlineConfig(_Section):
    run: RunSection = Field(default_factory=RunSection)
    kg: KGSection = Field(default_factory=KGSection)
    data: DataSection = Field(default_factory=DataSection)
    llm: OnlineLLMSection = Field(default_factory=OnlineLLMSection)
    embedding: EmbeddingSection = Field(default_factory=EmbeddingSection)
    plan: PlanSection = Field(default_factory=PlanSection)
    linking: LinkingSection = Field(default_factory=LinkingSection)
    ann: AnnSection = Field(default_factory=AnnSection)
    traverse: TraverseSection = Field(default_factory=TraverseSection)
    scoring: ScoringSection = Field(default_factory=ScoringSection)
    answer: AnswerSection = Field(default_factory=AnswerSection)
    neo4j: Neo4jSection = Field(default_factory=Neo4jSection)

    def as_dict(self) -> dict[str, Any]:
        return self.model_dump(mode="json")


def config_hash(config: OnlineConfig) -> str:
    return hashlib.sha256(json.dumps(config.as_dict(), sort_keys=True).encode("utf-8")).hexdigest()


def resolve_run_id(config: OnlineConfig) -> str:
    return config.run.run_id or "online-" + config_hash(config)[:12]


def resolve_output_dir(config: OnlineConfig) -> Path:
    return Path(config.run.output_dir.format(run_id=resolve_run_id(config)))


def load_online_config(
    path: Path | None,
    overrides: dict[str, Any] | None = None,
    *,
    split: str | None = None,
    variant: str | None = None,
) -> OnlineConfig:
    raw: dict[str, Any] = {}
    if path is not None:
        loaded = yaml.safe_load(Path(path).read_text(encoding="utf-8"))
        if loaded is not None:
            if not isinstance(loaded, dict):
                raise ValueError(f"Config file must contain a mapping: {path}")
            raw = loaded
    for dotted, value in (overrides or {}).items():
        _set_dotted(raw, dotted, value)
    if split is not None:
        _set_dotted(raw, "data.split", split)
    if variant is not None:
        _set_dotted(raw, "run.variant", variant)
    try:
        return OnlineConfig.model_validate(raw)
    except ValidationError as exc:
        raise OnlineStop("CONFIG_INVALID", config_errors(exc)) from exc


def config_errors(exc: ValidationError) -> str:
    """One line per bad key: removed keys ("extra_forbidden") and bad values such as a variant."""
    lines = []
    for err in exc.errors():
        key = ".".join(str(p) for p in err["loc"])
        if err["type"] == "extra_forbidden":
            lines.append(f"khóa không hợp lệ (đã bỏ hoặc gõ sai): {key}")
        elif key == "run.variant":
            lines.append(
                f"variant không hợp lệ: {err.get('input')!r} (chỉ có {', '.join(VARIANTS)})"
            )
        else:
            lines.append(f"{key}: {err['msg']}")
    return "; ".join(lines)


# --- prompts ---------------------------------------------------------------------------------
PROMPTS_DIR = "prompts"


def prompt_files(config: OnlineConfig) -> list[str]:
    """Prompt files of the run (spec 02 Q0 step 3)."""
    p = config.plan.prompt_version
    files = [f"{p}.system.txt", f"{p}.user.txt", f"{p}.fewshot.json"]
    files.append(f"{config.plan.repair_prompt_version}.user.txt")
    a = config.answer.prompt_version
    files += [f"{a}.system.txt", f"{a}.user.txt"]
    if a == "q8_answer_v5":  # M30: questions without options are sent with the v4 files
        files += ["q8_answer_v4.system.txt", "q8_answer_v4.user.txt"]
    if config.answer.q8b.enabled:  # spec 10: Q8b prompt, closed and open questions (D-M31-2)
        b = config.answer.q8b.prompt_version
        for version in (b, f"{b}_open"):
            files += [f"{version}.system.txt", f"{version}.user.txt"]
    return files


def prompt_hashes(config: OnlineConfig) -> dict[str, str]:
    directory = resolve_resource(PROMPTS_DIR)
    return {name: sha256_bytes((directory / name).read_bytes()) for name in prompt_files(config)}


def read_prompt(name: str) -> str:
    """Prompt text without the trailing newline of the file (same rule as the Offline loader)."""
    return (resolve_resource(PROMPTS_DIR) / name).read_text(encoding="utf-8").strip("\n")


# --- Q0 --------------------------------------------------------------------------------------
def git_commit() -> str | None:
    try:
        result = subprocess.run(
            ["git", "rev-parse", "HEAD"],
            cwd=REPO_ROOT,
            capture_output=True,
            text=True,
            timeout=10,
            check=False,
        )
    except (OSError, subprocess.SubprocessError):
        return None
    return result.stdout.strip() or None


def artifact_run_configs(config: OnlineConfig) -> list[dict[str, Any]]:
    if not config.kg.artifact_dirs:
        raise OnlineStop("ARTIFACT_MISSING", "kg.artifact_dirs is empty")
    found = []
    for directory in config.kg.artifact_dirs:
        path = Path(directory) / "run_config.json"
        if not path.is_file():
            raise OnlineStop("ARTIFACT_MISSING", f"{path} not found → chạy build trước")
        found.append(json.loads(path.read_text(encoding="utf-8")))
    return found


def check_embedding_compatible(config: OnlineConfig, run_configs: list[dict[str, Any]]) -> None:
    """Spec 02 Q0 step 4: every artifact used the same BGE model and revision."""
    for directory, rc in zip(config.kg.artifact_dirs, run_configs, strict=True):
        emb = (rc.get("config") or {}).get("embedding") or {}
        if (emb.get("model"), emb.get("revision")) != (
            config.embedding.model,
            config.embedding.revision,
        ):
            raise OnlineStop(
                "EMBEDDING_MISMATCH",
                f"artifact {directory} dùng {emb.get('model')}@{emb.get('revision')}, "
                f"cấu hình Online dùng {config.embedding.model}@{config.embedding.revision}",
            )


def chunk_embed_mode(config: OnlineConfig, run_configs: list[dict[str, Any]]) -> str:
    """Spec 02 Q0 step 4: ``vectors.chunk_embed_mode`` of the artifacts; all must agree."""
    modes = []
    for rc in run_configs:
        vectors = (rc.get("config") or {}).get("vectors") or {}
        modes.append(vectors.get("chunk_embed_mode") or "truncate")  # Offline default (K8.4)
    if len(set(modes)) > 1:
        pairs = ", ".join(f"{d}={m}" for d, m in zip(config.kg.artifact_dirs, modes, strict=True))
        raise OnlineStop("EMBEDDING_MISMATCH", f"chunk_embed_mode khác nhau giữa artifact: {pairs}")
    return modes[0]


def prepare_run(config: OnlineConfig) -> dict[str, Any]:
    """Q0: checks, hashes and the run_config.json payload (the caller writes it)."""
    run_configs = artifact_run_configs(config)
    check_embedding_compatible(config, run_configs)
    mode = chunk_embed_mode(config, run_configs)
    chash = config_hash(config)
    return {
        "config": config.as_dict(),
        "config_hash": chash,
        "run_id": resolve_run_id(config),
        "variant": config.run.variant,
        "chunk_embed_mode": mode,
        "prompt_hashes": prompt_hashes(config),
        "artifact_run_ids": [rc.get("run_id") for rc in run_configs],
        "artifact_config_hashes": [rc.get("config_hash") for rc in run_configs],
        "code_git_commit": git_commit(),
    }
