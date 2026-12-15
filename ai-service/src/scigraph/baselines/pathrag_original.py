"""Original PathRAG on the same sources and questions (Online spec 07, `pathrag-original-run`).

The PathRAG source in ``source.repo_dir`` is run unchanged at the pinned commit. Only two places
are replaced, both from the outside:

* the LLM function -> ``llm/ollama_client.py`` (same Qwen, temperature 0, seed 42, ``num_ctx``),
  every call logged with stage ``pathrag_index``, ``pathrag_keyword_extraction`` or
  ``pathrag_answer``;
* the embedding function -> ``embed/encoder.py`` (BGE at the pinned revision, normalized). PathRAG
  embeds its query keywords with the same function as its nodes: no query instruction.

Loading the code needs four outside patches that do not touch the algorithm (docs/DECISIONS.md
D-PR-3): empty modules for vllm / modelscope / aioboto3 when missing, ``ainsert`` / ``aquery``
instead of the broken sync wrappers, a new ``QueryParam`` per question, and clearing PathRAG's
answer cache before each question. Every algorithm parameter keeps the source default.

The index is built from the K1 Source texts of the Offline artifact (title + text per document).
Neither the SciGraph KG, the K2 chunks nor the gold file is read.
"""

from __future__ import annotations

import asyncio
import hashlib
import importlib
import json
import os
import re
import subprocess
import sys
import time
import types
from collections.abc import Callable
from pathlib import Path
from typing import Any, Literal, Protocol

import numpy as np
import yaml
from pydantic import BaseModel, ConfigDict, Field, ValidationError

from scigraph.config import REPO_ROOT, _set_dotted
from scigraph.llm.ollama_client import OllamaClient, Transport
from scigraph.online.answer import postprocess
from scigraph.online.config import OnlineLLMSection, git_commit
from scigraph.online.trace import RunWriter, describe

STAGES = ("pathrag_index", "pathrag_keyword_extraction", "pathrag_answer")
LOCAL_PATCHES = ["llm wrapper", "embedding wrapper"]
LOADING_PATCHES = [
    "empty module for vllm / modelscope / aioboto3 when not installed",
    "ainsert / aquery instead of insert / query",
    "a new QueryParam per question",
    "llm_response_cache cleared before each question",
]
INDEX_BATCH = 200  # documents per ainsert call: a failure loses one batch only (D-PR-4)
DEFAULT_MODE = "hybrid"  # the only mode kg_query accepts (QueryParam.mode: Literal["hybrid"])
_THINK = re.compile(r"<think>.*?</think>", re.DOTALL)


class PathRAGStop(Exception):
    def __init__(self, code: str, message: str) -> None:
        self.code = code
        self.message = message
        super().__init__(f"ERROR {code}: {message}")


class LLMFailure(Exception):
    """The LLM call failed after the client's retry; the question gets LLM_ERROR."""


# --- configuration (spec 00 4.2) ---------------------------------------------------------------
class _Section(BaseModel):
    model_config = ConfigDict(extra="forbid")


class RunSection(_Section):
    run_id: str | None = None
    output_dir: str = "runs/{run_id}"


class SourceSection(_Section):
    repo_dir: str = "third_party/PathRAG"
    commit: str | None = None


class DataSection(_Section):
    sources_from_artifact: str = ""
    questions: str = ""
    split_file: str | None = None
    split: Literal["dev", "test"] | None = None
    limit: int | None = Field(default=None, gt=0)  # trial runs only


class EmbeddingSection(_Section):
    model: str = "BAAI/bge-base-en-v1.5"
    revision: str = "a5beb1e3e68b9ab74eb54cfd186867f64f240e1a"
    device: str = "cpu"
    batch_size: int = Field(default=64, ge=1)
    normalize: bool = True


class QuerySection(_Section):
    mode: str | None = None  # null -> the source default (DEFAULT_MODE), written to run_config
    index_dir: str = "runs/{run_id}/pathrag_index"


class PathRAGConfig(_Section):
    run: RunSection = Field(default_factory=RunSection)
    source: SourceSection = Field(default_factory=SourceSection)
    data: DataSection = Field(default_factory=DataSection)
    llm: OnlineLLMSection = Field(default_factory=OnlineLLMSection)
    embedding: EmbeddingSection = Field(default_factory=EmbeddingSection)
    query: QuerySection = Field(default_factory=QuerySection)

    def as_dict(self) -> dict[str, Any]:
        return self.model_dump(mode="json")


def load_pathrag_config(
    path: Path | None, overrides: dict[str, Any] | None = None, *, split: str | None = None
) -> PathRAGConfig:
    raw: dict[str, Any] = {}
    if path is not None:
        loaded = yaml.safe_load(Path(path).read_text(encoding="utf-8"))
        raw = loaded or {}
    for dotted, value in (overrides or {}).items():
        _set_dotted(raw, dotted, value)
    if split is not None:
        _set_dotted(raw, "data.split", split)
    try:
        return PathRAGConfig.model_validate(raw)
    except ValidationError as exc:
        raise PathRAGStop("CONFIG_INVALID", str(exc)) from exc


def config_hash(config: PathRAGConfig) -> str:
    return hashlib.sha256(json.dumps(config.as_dict(), sort_keys=True).encode()).hexdigest()


def resolve_run_id(config: PathRAGConfig) -> str:
    return config.run.run_id or "pathrag-" + config_hash(config)[:12]


def resolve_dir(template: str, config: PathRAGConfig) -> Path:
    return Path(template.format(run_id=resolve_run_id(config)))


# --- source checks and default parameters -------------------------------------------------------
def repo_path(config: PathRAGConfig) -> Path:
    path = Path(config.source.repo_dir)
    return path if path.is_absolute() else REPO_ROOT / path


def check_source(config: PathRAGConfig) -> str:
    """The pinned commit (question O1) must be set and checked out in ``source.repo_dir``."""
    repo = repo_path(config)
    if not (repo / "PathRAG" / "PathRAG.py").is_file():
        raise PathRAGStop("PATHRAG_MISSING", f"không thấy mã PathRAG ở {repo}")
    if not config.source.commit:
        raise PathRAGStop("PATHRAG_COMMIT_MISSING", "source.commit chưa đặt (câu O1)")
    try:
        head = subprocess.run(
            ["git", "rev-parse", "HEAD"], cwd=repo, capture_output=True, text=True, check=False
        ).stdout.strip()
    except OSError:
        head = ""
    if (
        head
        and not head.startswith(config.source.commit)
        and not config.source.commit.startswith(head)
    ):
        raise PathRAGStop(
            "PATHRAG_COMMIT_MISMATCH",
            f"{repo} đang ở {head[:12]}, cấu hình cần {config.source.commit}",
        )
    return head or config.source.commit


def _number(text: str, pattern: str) -> float | int | None:
    match = re.search(pattern, text)
    if match is None:
        return None
    value = match.group(1)
    return float(value) if "." in value else int(value)


def read_pathrag_params(repo: Path) -> dict[str, Any]:
    """Default parameters read from the PathRAG source (spec 07 2.2), with file and line."""
    base = (repo / "PathRAG" / "base.py").read_text(encoding="utf-8")
    operate = (repo / "PathRAG" / "operate.py").read_text(encoding="utf-8")
    main = (repo / "PathRAG" / "PathRAG.py").read_text(encoding="utf-8")
    return {
        "N": _number(base, r"top_k:\s*int\s*=\s*(\d+)"),  # QueryParam.top_k: retrieved nodes
        "alpha": _number(operate, r"alpha\s*=\s*([\d.]+)"),
        "theta": _number(operate, r"threshold\s*=\s*([\d.]+)"),
        "top_k": _number(operate, r"total_edges\s*=\s*(\d+)"),  # K: paths kept for the prompt
        "max_path_hops": 3 if "three_hop_paths" in operate else None,
        "query_param_mode_default": (re.search(r'mode:.*=\s*"(\w+)"', base) or [None, None])[1],
        "response_type": (re.search(r'response_type:\s*str\s*=\s*"([^"]+)"', base) or [0, 0])[1],
        "max_token_for_text_unit": _number(base, r"max_token_for_text_unit:\s*int\s*=\s*(\d+)"),
        "max_token_for_global_context": _number(
            base, r"max_token_for_global_context:\s*int\s*=\s*(\d+)"
        ),
        "max_token_for_local_context": _number(
            base, r"max_token_for_local_context:\s*int\s*=\s*(\d+)"
        ),
        "chunk_token_size": _number(main, r"chunk_token_size:\s*int\s*=\s*(\d+)"),
        "chunk_overlap_token_size": _number(main, r"chunk_overlap_token_size:\s*int\s*=\s*(\d+)"),
        "entity_extract_max_gleaning": _number(
            main, r"entity_extract_max_gleaning:\s*int\s*=\s*(\d+)"
        ),
    }


# --- LLM and embedding wrappers -----------------------------------------------------------------
class Recorder:
    """Counts calls and tokens of the current phase ("index" or a question_id)."""

    def __init__(self, num_ctx: int, margin: int = 512) -> None:
        self.phase = "index"
        self.limit = num_ctx - margin
        self.reset()

    def reset(self) -> None:
        self.logs: list[dict[str, Any]] = []
        self.keywords_raw: str | None = None
        self.answer_system: str | None = None
        self.answer_user: str | None = None

    def tokens(self) -> tuple[int, int]:
        prompt = sum(int(r.get("prompt_eval_count") or 0) for r in self.logs)
        output = sum(int(r.get("eval_count") or 0) for r in self.logs)
        return prompt, output

    def overflow(self) -> bool:
        return any(int(r.get("prompt_eval_count") or 0) >= self.limit for r in self.logs)


def make_llm_func(client: OllamaClient, recorder: Recorder, prompt_version: str) -> Callable:
    async def qwen_complete(
        prompt: str,
        system_prompt: str | None = None,
        history_messages: list[dict[str, str]] | None = None,
        keyword_extraction: bool = False,
        **kwargs: Any,
    ) -> str:
        keyword_extraction = kwargs.pop("keyword_extraction", keyword_extraction)
        if keyword_extraction:
            stage = "pathrag_keyword_extraction"
        elif recorder.phase != "index" and system_prompt:
            stage = "pathrag_answer"
        else:
            stage = "pathrag_index"
        messages = [{"role": "system", "content": system_prompt}] if system_prompt else []
        messages += list(history_messages or [])
        messages.append({"role": "user", "content": prompt})
        result = await asyncio.to_thread(
            client.call_chat,
            stage=stage,
            chunk_id=recorder.phase,
            prompt_version=prompt_version,
            messages=messages,
            json_format=keyword_extraction,
        )
        recorder.logs += [
            {**row, "question_id": recorder.phase, "stage": stage} for row in result.logs
        ]
        if not result.ok:
            raise LLMFailure(result.error_message or result.error_code or "LLM_CALL_FAILED")
        content = _THINK.sub("", result.parsed["text"]).strip()
        if stage == "pathrag_keyword_extraction":
            recorder.keywords_raw = content
        elif stage == "pathrag_answer":
            recorder.answer_system, recorder.answer_user = system_prompt, prompt
        return content

    return qwen_complete


def make_embed_func(encoder: Any) -> Callable:
    async def bge_embed(texts: list[str]) -> np.ndarray:
        return np.asarray(encoder.encode(list(texts)), dtype=np.float32)

    return bge_embed


def default_encoder_factory(config: PathRAGConfig) -> Any:
    from scigraph.embed.encoder import load_encoder

    e = config.embedding
    return load_encoder(
        e.model, e.revision, device=e.device, batch_size=e.batch_size, normalize=e.normalize
    )


# --- the PathRAG engine -------------------------------------------------------------------------
class Engine(Protocol):
    fail_response: str

    def insert(self, docs: list[str]) -> None: ...

    def query(self, question: str, mode: str) -> str: ...

    def graph_size(self) -> tuple[int, int]: ...


def _stub_if_missing(name: str, attrs: dict[str, Any]) -> None:
    try:
        importlib.import_module(name)
    except Exception:  # noqa: BLE001 - any import failure: the module is not used with Ollama
        module = types.ModuleType(name)
        for key, value in attrs.items():
            setattr(module, key, value)
        sys.modules[name] = module


class _Unused:
    def __init__(self, *args: Any, **kwargs: Any) -> None:
        raise RuntimeError("empty stand-in module: not used with Ollama")


def _set_cache_env() -> None:
    """BGE cache at the pinned revision and the tiktoken table kept in the repo (offline runs)."""
    hf = REPO_ROOT / "models" / "huggingface"
    if "HF_HOME" not in os.environ and hf.is_dir():
        os.environ["HF_HOME"] = str(hf)
    os.environ.setdefault("TIKTOKEN_CACHE_DIR", str(REPO_ROOT / "models" / "tiktoken"))


class OriginalEngine:
    """The PathRAG class of the pinned source, driven with ainsert / aquery."""

    def __init__(
        self,
        repo: Path,
        index_dir: Path,
        llm_func: Callable,
        embed_func: Callable,
        config: PathRAGConfig,
    ) -> None:
        _set_cache_env()
        for name, attrs in (
            ("vllm", {"LLM": _Unused}),
            ("modelscope", {"AutoTokenizer": _Unused, "AutoModelForCausalLM": _Unused}),
            ("aioboto3", {"Session": _Unused}),
        ):
            _stub_if_missing(name, attrs)
        if str(repo) not in sys.path:
            sys.path.insert(0, str(repo))
        from PathRAG import PathRAG, QueryParam  # type: ignore[import-not-found]
        from PathRAG.prompt import PROMPTS  # type: ignore[import-not-found]
        from PathRAG.utils import EmbeddingFunc  # type: ignore[import-not-found]

        index_dir.mkdir(parents=True, exist_ok=True)
        self.QueryParam = QueryParam
        self.fail_response = PROMPTS["fail_response"]
        self.rag = PathRAG(
            working_dir=str(index_dir),
            llm_model_func=llm_func,
            llm_model_name=config.llm.model,
            llm_model_max_async=config.llm.concurrency,
            embedding_func=EmbeddingFunc(embedding_dim=768, max_token_size=8192, func=embed_func),
        )
        self.loop = asyncio.new_event_loop()

    def insert(self, docs: list[str]) -> None:
        self.loop.run_until_complete(self.rag.ainsert(docs))

    def query(self, question: str, mode: str) -> str:
        self.rag.llm_response_cache._data.clear()  # the cache key ignores model and response type
        param = self.QueryParam(mode=mode)
        return str(self.loop.run_until_complete(self.rag.aquery(question, param=param)))

    def graph_size(self) -> tuple[int, int]:
        graph = self.rag.chunk_entity_relation_graph._graph
        return graph.number_of_nodes(), graph.number_of_edges()


# --- data ---------------------------------------------------------------------------------------
def load_documents(config: PathRAGConfig) -> list[str]:
    """One document per K1 Source: title, newline, text (the normalized K1 text)."""
    graph_path = Path(config.data.sources_from_artifact) / "extracted_graph.json"
    if not graph_path.is_file():
        raise PathRAGStop("ARTIFACT_MISSING", f"{graph_path} not found")
    graph = json.loads(graph_path.read_text(encoding="utf-8"))
    sources = sorted(graph.get("sources", []), key=lambda s: s["source_id"])
    return [f"{s['title']}\n{s['text']}" for s in sources]


def load_questions(config: PathRAGConfig) -> list[tuple[str, str]]:
    path = Path(config.data.questions)
    if not path.is_file():
        raise PathRAGStop("QUESTIONS_MISSING", f"{path} not found")
    rows = []
    for line in path.read_text(encoding="utf-8").splitlines():
        if line.strip():
            row = json.loads(line)
            rows.append((str(row.get("question_id") or row.get("record_id")), str(row["question"])))
    if config.data.split_file:
        if config.data.split is None:
            raise PathRAGStop("SPLIT_MISSING", "data.split_file is set: choose --split dev|test")
        wanted = set(
            json.loads(Path(config.data.split_file).read_text(encoding="utf-8"))[config.data.split]
        )
        rows = [r for r in rows if r[0] in wanted]
    if config.data.limit is not None:
        rows = rows[: config.data.limit]
    return rows


def _read_jsonl(path: Path) -> list[dict[str, Any]]:
    if not path.is_file():
        return []
    return [json.loads(x) for x in path.read_text(encoding="utf-8").splitlines() if x.strip()]


def _append_jsonl(path: Path, rows: list[dict[str, Any]]) -> None:
    with path.open("a", encoding="utf-8", newline="\n") as stream:
        for row in rows:
            stream.write(json.dumps(row, ensure_ascii=False, sort_keys=True) + "\n")


# --- index --------------------------------------------------------------------------------------
def build_index(
    engine: Engine, docs: list[str], recorder: Recorder, index_dir: Path, log: Callable[[str], None]
) -> dict[str, Any]:
    """Insert the documents in batches; costs of every batch (also failed ones, and of earlier
    runs on the same index_dir) add up in index_batches.jsonl."""
    docs_sha = hashlib.sha256("\x1f".join(docs).encode()).hexdigest()
    report_path = index_dir / "index_report.json"
    if report_path.is_file():
        old = json.loads(report_path.read_text(encoding="utf-8"))
        if old.get("documents_sha256") == docs_sha and old.get("complete"):
            log(f"[index] reuse {index_dir} ({old.get('documents')} documents)")
            return old
    index_dir.mkdir(parents=True, exist_ok=True)
    batches_path = index_dir / "index_batches.jsonl"
    calls_path = index_dir / "index_llm_calls.jsonl"
    recorder.phase = "index"
    for start in range(0, len(docs), INDEX_BATCH):
        batch = docs[start : start + INDEX_BATCH]
        recorder.reset()
        began = time.perf_counter()
        completed = False
        try:
            engine.insert(batch)
            completed = True
        finally:
            prompt, output = recorder.tokens()
            _append_jsonl(calls_path, recorder.logs)
            _append_jsonl(
                batches_path,
                [{
                    "docs": [start, start + len(batch)], "completed": completed,
                    "seconds": round(time.perf_counter() - began, 3),
                    "llm_calls": len(recorder.logs), "prompt_tokens": prompt,
                    "output_tokens": output, "context_overflow": recorder.overflow(),
                }],
            )  # fmt: skip
        log(f"[index] {min(start + INDEX_BATCH, len(docs))}/{len(docs)} documents")
    batches = _read_jsonl(batches_path)
    nodes, edges = engine.graph_size()
    report = {
        "documents": len(docs),
        "documents_sha256": docs_sha,
        "complete": True,
        "entities": nodes,
        "relations": edges,
        "llm_calls": sum(b["llm_calls"] for b in batches),
        "prompt_tokens": sum(b["prompt_tokens"] for b in batches),
        "output_tokens": sum(b["output_tokens"] for b in batches),
        "seconds": round(sum(b["seconds"] for b in batches), 3),
        "batches": len(batches),
        "context_overflow_batches": sum(1 for b in batches if b.get("context_overflow")),
    }
    report_path.write_text(json.dumps(report, indent=2), encoding="utf-8")
    return report


# --- run ----------------------------------------------------------------------------------------
def _stderr(message: str) -> None:
    print(message, file=sys.stderr, flush=True)


def run_pathrag_original(
    config: PathRAGConfig,
    *,
    force: bool = False,
    transport: Transport | None = None,
    encoder_factory: Callable[[PathRAGConfig], Any] = default_encoder_factory,
    engine_factory: Callable[..., Engine] | None = None,
    log: Callable[[str], None] = _stderr,
    sleep: Callable[[float], None] = time.sleep,
) -> dict[str, Any]:
    commit = check_source(config)
    repo = repo_path(config)
    params = read_pathrag_params(repo)
    mode = config.query.mode or DEFAULT_MODE
    chash = config_hash(config)
    run_id = resolve_run_id(config)
    output_dir = resolve_dir(config.run.output_dir, config)
    index_dir = resolve_dir(config.query.index_dir, config)
    writer = RunWriter(output_dir, chash, force=force)
    done = writer.prepare()
    writer.write_json(
        "run_config.json",
        {
            "config": config.as_dict(),
            "config_hash": chash,
            "run_id": run_id,
            "variant": "pathrag",
            "pathrag_source_commit": commit,
            "pathrag_query_mode": mode,
            "pathrag_params": params,
            "local_patches": LOCAL_PATCHES,
            "loading_patches": LOADING_PATCHES,
            "code_git_commit": git_commit(),
        },
    )
    docs = load_documents(config)
    questions = load_questions(config)
    client = OllamaClient(
        config.llm, cache_dir=Path(config.llm.cache_dir), transport=transport, sleep=sleep
    )
    recorder = Recorder(config.llm.num_ctx)
    prompt_version = f"pathrag-{commit[:12]}"
    llm_func = make_llm_func(client, recorder, prompt_version)
    embed_func = make_embed_func(encoder_factory(config))
    factory = engine_factory or OriginalEngine
    engine = factory(repo, index_dir, llm_func, embed_func, config)
    report = build_index(engine, docs, recorder, index_dir, log)
    writer.write_json("index_report.json", report)
    todo = [(q, t) for q, t in questions if q not in done]
    log(f"[pathrag] {len(todo)} questions to run ({len(done)} already in results.jsonl)")
    for index, (qid, question) in enumerate(todo, 1):
        recorder.phase = qid
        recorder.reset()
        began = time.perf_counter()
        failure, error, raw = None, None, None
        try:
            raw = engine.query(question, mode)
        except LLMFailure as exc:
            failure, error = "LLM_ERROR", str(exc)
        except Exception as exc:  # noqa: BLE001 - a PathRAG error must not stop the run
            failure, error = "PATHRAG_ERROR", f"{type(exc).__name__}: {exc}"[:500]
        answer = "unknown" if failure else postprocess(raw)
        seconds = round(time.perf_counter() - began, 4)
        prompt, output = recorder.tokens()
        trace = {
            "question": question,
            "keywords_raw": recorder.keywords_raw,
            "pathrag_context": recorder.answer_system,
            "answer": {
                "system": recorder.answer_system,
                "prompt": recorder.answer_user,
                "raw_output": raw,
                "answer": answer,
                "context_overflow": recorder.overflow(),
            },
            "pathrag_fail_response": raw is not None
            and raw.strip() == engine.fail_response.strip(),
        }
        if failure:
            trace.update({"failure_codes": [failure], "error": error})
        result = {
            "question_id": qid,
            "kg_scope_id": None,
            "config_hash": chash,
            "variant": "pathrag",
            "plan_type": None,
            "failure_code": failure,
            "qwen_answer": answer,
            "graph_answer": None,
            "top_paths": [],
            "chunk_ids": [],
            "computed": None,
        }
        cost = {
            "question_id": qid,
            "llm_calls": len(recorder.logs),
            "prompt_tokens": prompt,
            "output_tokens": output,
            "chunk_chars": 0,
            "seconds": {"total": seconds},
        }
        writer.write_trace(qid, trace)
        writer.append("llm_outputs.jsonl", recorder.logs)
        writer.append(
            "flags.jsonl", [{"question_id": qid, "context_overflow": recorder.overflow()}]
        )
        writer.append("cost.jsonl", [cost])
        writer.append("results.jsonl", [result])
        if index % 10 == 0 or index == len(todo):
            log(f"[pathrag] {index}/{len(todo)} {qid} -> {answer[:60]!r}")
    summary = {"run_id": run_id, "variant": "pathrag", **writer.summary(), "index": report}
    summary["llm_calls_per_question"] = describe(
        [float(c["llm_calls"]) for c in _read_jsonl(output_dir / "cost.jsonl")]
    )
    writer.write_json("summary.json", summary)
    return {"output_dir": str(output_dir), **summary}
