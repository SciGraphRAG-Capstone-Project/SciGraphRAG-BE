"""Spec 11 on 2Wiki: the evaluation protocol of PathRAG plus EM/F1 on the same long answers.

Steps (each resumable; finished question ids are skipped):

* ``sg_long_answer``: SciGraph_V2 long answer. The final answer prompt that the V2 run sent
  (trace ``q8b.prompt`` when Q8b ran, else ``answer.prompt``) is re-sent with only the output
  format changed to PathRAG's: the ``---Target response length and format---`` block becomes
  ``Multiple Paragraphs``, the short-format lines of ``---Answer options---`` are dropped and the
  last line of PathRAG's ``rag_response`` is appended. Passages, paths and related facts are kept
  byte for byte, so retrieval (and the Q8b trigger) is the one of the reported V2 run.
* ``pathrag_long_collect``: reads a ``run_pathrag_A.py query --answer-style default`` output and
  checks that every answer prompt is PathRAG's ``rag_response`` with ``Multiple Paragraphs``.
* ``extract_short``: short answer from (question, long answer) only, same Qwen and prompt for both
  systems, then Q8.7 post-processing -> EM / F1.
* ``judge_pairwise``: the pairwise judge prompt of the PathRAG repository (README, five criteria),
  both presentation orders, win rate averaged over the two orders (PathRAG paper 5.1.4).
* ``eval_dual``: metrics, tests and ``report_dual.md``.
"""

from __future__ import annotations

import json
import random
import re
import time
from collections import Counter, defaultdict
from collections.abc import Callable
from pathlib import Path
from statistics import fmean, median
from typing import Any

from scigraph.config import REPO_ROOT
from scigraph.eval.normalize import gold_answers, norm
from scigraph.eval.stats import _binomial_two_sided, holm, mcnemar, paired_bootstrap
from scigraph.ids import canonical_json, sha256_text

PROMPT_DIR = REPO_ROOT / "prompts"
LONG_VERSION = "q8_answer_long_v1"
EXTRACT_VERSION = "extract_short_v1"
JUDGE_VERSION = "judge_pathrag_v1"
DIMENSIONS = ("Comprehensiveness", "Diversity", "logicality", "Coherence", "Relevance")
SYSTEMS = ("pathrag", "sg_v2")  # A = PathRAG, B = SciGraph_V2 in every pair
TARGET = "---Target response length and format---"
OPTIONS = "---Answer options---"
SHORT_FORMAT_START = "Reply with the shortest possible answer"
SHORT_OPTION_LINES = frozenset(
    {"Reply with exactly one of them. Do not reply unknown.", "Reply yes or no. Do not reply unknown."}
)
_THINK = re.compile(r"<think>.*?</think>", re.DOTALL)
_JUDGE_SLOTS = re.compile(r"\{(query|answer1|answer2)\}")
_FILL = re.compile(r"\{([a-z_]+)\}")


# --- small helpers --------------------------------------------------------------------------
def read_jsonl(path: Path) -> list[dict[str, Any]]:
    path = Path(path)
    if not path.is_file():
        return []
    return [json.loads(x) for x in path.read_text(encoding="utf-8").splitlines() if x.strip()]


def append_jsonl(path: Path, rows: list[dict[str, Any]]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("a", encoding="utf-8", newline="\n") as stream:
        for row in rows:
            stream.write(json.dumps(row, ensure_ascii=False, sort_keys=True) + "\n")


def write_json(path: Path, value: Any) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2), encoding="utf-8")


def prompt_text(name: str) -> str:
    return (PROMPT_DIR / name).read_text(encoding="utf-8")


def prompt_hashes(names: list[str]) -> dict[str, str]:
    return {n: sha256_text(prompt_text(n)) for n in names}


def split_ids(split_file: str | None, split: str | None) -> list[str] | None:
    if not split_file:
        return None
    data = json.loads(Path(split_file).read_text(encoding="utf-8"))
    if split not in ("dev", "test"):
        raise ValueError("--split dev|test is required with --split-file")
    return list(data[split])


def load_questions(path: Path) -> dict[str, str]:
    out = {}
    for row in read_jsonl(path):
        out[str(row.get("question_id") or row.get("record_id"))] = str(row["question"])
    return out


def load_gold(path: Path) -> dict[str, dict[str, Any]]:
    out = {}
    for row in read_jsonl(path):
        g = dict(row)
        g.setdefault("question_id", g.get("record_id"))
        if g.get("question_type") is None and g.get("type") is not None:
            g["question_type"] = g["type"]
        if "is_yes_no" not in g:
            g["is_yes_no"] = str(g.get("answer") or "").strip().lower() in {"yes", "no"}
        out[str(g["question_id"])] = g
    return out


def words(text: str | None) -> int:
    return len((text or "").split())


def _log(message: str) -> None:
    print(message, flush=True)


# --- prompt of the SciGraph long answer -------------------------------------------------------
def _block(text: str, header: str) -> tuple[int, int, int] | None:
    """(header start, content start, content end) of a ``---Header---`` block, or None."""
    start = text.find(header + "\n\n")
    if start < 0:
        return None
    content = start + len(header) + 2
    end = text.find("\n\n\n---", content)
    if end < 0:
        end = len(text.rstrip("\n"))
    return start, content, end


def to_long_system(system: str, fmt: str | None = None, tail: str | None = None) -> str:
    """Q8 / Q8b system prompt -> the same prompt with PathRAG's long output format."""
    fmt = prompt_text(f"{LONG_VERSION}.format.txt") if fmt is None else fmt
    tail = prompt_text(f"{LONG_VERSION}.tail.txt") if tail is None else tail
    target = _block(system, TARGET)
    if target is None:
        raise ValueError("no ---Target response length and format--- block")
    _, content, end = target
    if not system[content:end].startswith(SHORT_FORMAT_START):
        raise ValueError("unexpected target format block: " + system[content:end][:80])
    text = system[:content] + fmt + system[end:]
    options = _block(text, OPTIONS)
    if options is not None:
        start, content, end = options
        kept = [
            line
            for line in text[content:end].split("\n")
            if line.strip() and line.strip() not in SHORT_OPTION_LINES
        ]
        if kept:
            text = text[:content] + "\n".join(kept) + text[end:]
        else:  # yes/no block: nothing but the format line -> drop the block
            text = text[:start] + text[end + 3 :]
    return text.rstrip("\n") + "\n\n" + tail + "\n"


def _final_prompt(result: dict[str, Any], trace: dict[str, Any]) -> tuple[str, dict[str, str]]:
    q8b = trace.get("q8b") or {}
    prompt = q8b.get("prompt") if isinstance(q8b, dict) else None
    if result.get("q8b_used") and q8b.get("ok") and isinstance(prompt, dict):
        return "q8b", prompt
    return "q8", trace["answer"]["prompt"]


class _Failures:
    """D-S11-RUN-1: a call that fails at the transport level (Ollama down, timeout after the client's
    retry) is not written to the output, so the same command run again retries it. The run stops
    after ``limit`` failures in a row; the command then exits non-zero."""

    def __init__(self, name: str, log: Callable[[str], None], limit: int = 3) -> None:
        self.name, self.log, self.limit, self.n, self.row = name, log, limit, 0, 0

    def add(self, qid: str, error: str | None) -> bool:
        self.n += 1
        self.row += 1
        self.log(f"[{self.name}] {qid}: call failed, not saved (rerun retries it): {error}")
        if self.row >= self.limit:
            self.log(f"[{self.name}] {self.row} failures in a row: stopping")
            return True
        return False

    def ok(self) -> None:
        self.row = 0


def _make_qwen(model: str, base_url: str, cache_dir: Path, num_ctx: int, transport=None):
    from scigraph.llm.ollama_client import OllamaClient
    from scigraph.online.config import OnlineLLMSection

    section = OnlineLLMSection(
        model=model, base_url=base_url, num_ctx=num_ctx, temperature=0, seed=42, think=False,
        timeout_s=600, cache_dir=str(cache_dir),
    )  # fmt: skip
    return OllamaClient(section, cache_dir=cache_dir, transport=transport)


def _call(client, stage: str, qid: str, version: str, system: str, user: str) -> dict[str, Any]:
    began = time.perf_counter()
    result = client.call_text(
        stage=stage, chunk_id=qid, prompt_version=version, system=system, user=user
    )
    log = result.logs[-1] if result.logs else {}
    return {
        "ok": result.ok,
        "text": _THINK.sub("", result.parsed["text"]).strip() if result.ok else None,
        "error": result.error_message,
        "prompt_tokens": int(log.get("prompt_eval_count") or 0),
        "output_tokens": int(log.get("eval_count") or 0),
        "cache_hit": bool(log.get("cache_hit")),
        "seconds": round(time.perf_counter() - began, 3),
        "logs": result.logs,
    }


def sg_long_answer(
    run_dir: Path,
    out_dir: Path,
    *,
    split_file: str | None,
    split: str | None,
    model: str = "qwen3.5:9b",
    base_url: str = "http://localhost:11434",
    num_ctx: int = 32768,
    cache_dir: Path = Path("artifacts/_llm_cache_long_v1"),
    limit: int | None = None,
    client=None,
    log: Callable[[str], None] = _log,
) -> dict[str, Any]:
    run_dir, out_dir = Path(run_dir), Path(out_dir)
    client = client or _make_qwen(model, base_url, cache_dir, num_ctx)
    results = read_jsonl(run_dir / "results.jsonl")
    wanted = split_ids(split_file, split)
    if wanted is not None:
        keep = set(wanted)
        results = [r for r in results if r["question_id"] in keep]
        missing = keep - {r["question_id"] for r in results}
        if missing:
            raise ValueError(f"{len(missing)} split questions are not in {run_dir}/results.jsonl")
    if limit:
        results = results[:limit]
    source_config = json.loads((run_dir / "run_config.json").read_text(encoding="utf-8"))
    config = {
        "variant": "sg_v2",
        "step": "sg_long_answer",
        "source_run": str(run_dir),
        "source_run_id": source_config.get("run_id") or source_config.get("config", {}).get("run", {}).get("run_id"),
        "source_config_hash": source_config.get("config_hash"),
        "split_file": split_file,
        "split": split,
        "n_questions": len(results),
        "llm": {"model": model, "temperature": 0, "seed": 42, "num_ctx": num_ctx, "think": False},
        "prompt_version": LONG_VERSION,
        "prompt_files": prompt_hashes([f"{LONG_VERSION}.format.txt", f"{LONG_VERSION}.tail.txt"]),
        "transformation": [
            "final prompt of the V2 run: trace q8b.prompt if Q8b ran, else answer.prompt",
            "target format block -> 'Multiple Paragraphs' (PathRAG default response_type)",
            "Answer options: short-format lines dropped, choice line kept",
            "last line of PathRAG rag_response appended",
            "passages, paths, related facts, user message unchanged",
        ],
    }
    config["config_hash"] = sha256_text(canonical_json(config))
    write_json(out_dir / "run_config.json", config)
    done = {r["question_id"] for r in read_jsonl(out_dir / "results_long.jsonl")}
    todo = [r for r in results if r["question_id"] not in done]
    log(f"[sg-long] {len(todo)} questions to run ({len(done)} done)")
    failed = _Failures("sg-long", log)
    for i, r in enumerate(todo, 1):
        qid = r["question_id"]
        trace = json.loads((run_dir / "traces" / f"{qid}.json").read_text(encoding="utf-8"))
        source, prompt = _final_prompt(r, trace)
        system = to_long_system(prompt["system"])
        out = _call(client, "q8_long", qid, LONG_VERSION, system, prompt["user"])
        if not out["ok"]:  # D-S11-RUN-1: not written, so a rerun calls it again
            if failed.add(qid, out["error"]):
                break
            continue
        failed.ok()
        row = {
            "question_id": qid,
            "variant": "sg_v2",
            "answer_long": out["text"] or "",
            "failure_code": None,
            "error": None,
            "source_prompt": source,
            "short_answer_v2": r.get("qwen_answer"),
            "prompt_sha256": sha256_text(canonical_json([system, prompt["user"]])),
            "context_tokens": out["prompt_tokens"],
            "answer_long_tokens": out["output_tokens"],
            "answer_long_words": words(out["text"]),
            "context_overflow": out["prompt_tokens"] >= num_ctx - 512,
            "cache_hit": out["cache_hit"],
            "seconds": out["seconds"],
            "config_hash": config["config_hash"],
        }
        append_jsonl(out_dir / "prompts.jsonl", [{"question_id": qid, "system": system, "user": prompt["user"]}])
        append_jsonl(out_dir / "llm_outputs.jsonl", out["logs"])
        append_jsonl(out_dir / "results_long.jsonl", [row])
        if i % 10 == 0 or i == len(todo):
            log(f"[sg-long] {i}/{len(todo)} {qid} ({out['seconds']}s, {row['answer_long_words']} words)")
    return {"out": str(out_dir), "questions": len(results), "ran": len(todo), "failed": failed.n}


# --- PathRAG long answers -------------------------------------------------------------------
def pathrag_rag_response(repo: Path = REPO_ROOT / "third_party" / "PathRAG") -> str:
    text = (repo / "PathRAG" / "prompt.py").read_text(encoding="utf-8")
    match = re.search(r'PROMPTS\["rag_response"\] = """(.*?)"""', text, re.DOTALL)
    if not match:
        raise ValueError("rag_response not found in PathRAG/prompt.py")
    return match.group(1)


def pathrag_long_collect(
    pathrag_out: Path, out_dir: Path, *, response_type: str = "Multiple Paragraphs"
) -> dict[str, Any]:
    """Copy a run_pathrag_A.py default-style run into results_long.jsonl, checking every prompt."""
    pathrag_out, out_dir = Path(pathrag_out), Path(out_dir)
    config = json.loads((pathrag_out / "run_config.json").read_text(encoding="utf-8"))
    if config.get("response_type") != response_type:
        raise ValueError(f"{pathrag_out}: response_type is {config.get('response_type')!r}")
    template = pathrag_rag_response()
    head, tail = template.split("{context_data}")
    head = head.replace("{response_type}", response_type)
    calls = defaultdict(dict)
    for c in read_jsonl(pathrag_out / "llm_calls.jsonl"):
        if c.get("kind") == "answer":
            calls[c["phase"]] = c
    rows, bad = [], []
    for r in read_jsonl(pathrag_out / "results.jsonl"):
        qid = r["question_id"]
        trace_path = pathrag_out / "traces" / f"{qid}.json"
        trace = json.loads(trace_path.read_text(encoding="utf-8")) if trace_path.is_file() else {}
        context = trace.get("answer_prompt_context") or ""
        if r.get("failure_code") is None and not (context.startswith(head) and context.endswith(tail)):
            bad.append(qid)
        c = calls.get(qid, {})
        answer = (r.get("raw_answer") or "").strip()
        rows.append({
            "question_id": qid, "variant": "pathrag", "answer_long": answer,
            "failure_code": r.get("failure_code"), "error": r.get("error_message"),
            "context_tokens": c.get("prompt_tokens"), "answer_long_tokens": c.get("completion_tokens"),
            "answer_long_words": words(answer), "context_overflow": bool(r.get("ctx_truncated")),
            "seconds": c.get("seconds"),
        })  # fmt: skip
    if bad:
        raise ValueError(f"{len(bad)} answer prompts differ from rag_response, e.g. {bad[:3]}")
    out_dir.mkdir(parents=True, exist_ok=True)
    (out_dir / "results_long.jsonl").write_text(
        "".join(json.dumps(x, ensure_ascii=False, sort_keys=True) + "\n" for x in rows),
        encoding="utf-8",
    )
    write_json(out_dir / "run_config.json", {
        "variant": "pathrag", "step": "pathrag_long_collect", "source_run": str(pathrag_out),
        "source_run_id": config.get("run_id"), "response_type": response_type,
        "prompt_check": f"{len(rows)} prompts = rag_response with response_type {response_type!r}",
        "rag_response_sha256": sha256_text(template), "n_questions": len(rows),
    })  # fmt: skip
    return {"out": str(out_dir), "questions": len(rows), "prompt_check": "OK"}


# --- short answers for EM / F1 --------------------------------------------------------------
def fill(template: str, **values: str) -> str:
    return _FILL.sub(lambda m: values.get(m.group(1), m.group(0)), template)


def extract_short(
    long_dir: Path,
    questions_path: Path,
    *,
    model: str = "qwen3.5:9b",
    base_url: str = "http://localhost:11434",
    cache_dir: Path = Path("artifacts/_llm_cache_extract_v1"),
    client=None,
    log: Callable[[str], None] = _log,
) -> dict[str, Any]:
    from scigraph.online.answer import postprocess

    long_dir = Path(long_dir)
    client = client or _make_qwen(model, base_url, cache_dir, 8192)
    questions = load_questions(questions_path)
    system_t = prompt_text(f"{EXTRACT_VERSION}.system.txt")
    user_t = prompt_text(f"{EXTRACT_VERSION}.user.txt")
    done = {r["question_id"] for r in read_jsonl(long_dir / "extract_short.jsonl")}
    todo = [r for r in read_jsonl(long_dir / "results_long.jsonl") if r["question_id"] not in done]
    log(f"[extract] {long_dir}: {len(todo)} to run ({len(done)} done)")
    failed = _Failures("extract", log)
    for i, r in enumerate(todo, 1):
        qid, answer = r["question_id"], (r.get("answer_long") or "").strip()
        if r.get("failure_code") or not answer:
            row = {"question_id": qid, "pred_short": "unknown", "raw": None, "skipped": True}
        else:
            user = fill(user_t, question=questions[qid], answer_long=answer)
            out = _call(client, "extract_short", qid, EXTRACT_VERSION, system_t, user)
            append_jsonl(long_dir / "extract_llm_outputs.jsonl", out["logs"])
            if not out["ok"]:  # D-S11-RUN-1: not written, so a rerun calls it again
                if failed.add(qid, out["error"]):
                    break
                continue
            failed.ok()
            row = {"question_id": qid, "pred_short": postprocess(out["text"]), "raw": out["text"],
                   "skipped": False}  # fmt: skip
        append_jsonl(long_dir / "extract_short.jsonl", [row])
        if i % 50 == 0 or i == len(todo):
            log(f"[extract] {i}/{len(todo)}")
    write_json(long_dir / "extract_config.json", {
        "prompt_version": EXTRACT_VERSION, "model": model, "temperature": 0, "seed": 42,
        "num_ctx": 8192, "postprocess": "scigraph.online.answer.postprocess (Q8.7)",
        "prompt_files": prompt_hashes([f"{EXTRACT_VERSION}.system.txt", f"{EXTRACT_VERSION}.user.txt"]),
    })  # fmt: skip
    return {"out": str(long_dir / "extract_short.jsonl"), "ran": len(todo), "failed": failed.n}


# --- pairwise judge -------------------------------------------------------------------------
class JudgeOutputAborted(RuntimeError):
    """D-S11-RUN-4: Ollama stopped the generation itself ("prediction aborted, token repeat limit
    reached", HTTP 500). The model's output is unusable, not the transport: with temperature 0 and
    seed 42 a rerun aborts the same way, so the attempt is handled like a broken JSON reply."""


class JudgeClient:
    """Plain Ollama /api/chat client for the judge (gpt-oss needs ``think`` = "low")."""

    def __init__(
        self,
        model: str,
        *,
        base_url: str = "http://localhost:11434",
        think: str | None = "low",
        num_ctx: int = 8192,
        json_format: bool = True,
        cache_dir: Path = Path("artifacts/_judge_cache"),
        timeout_s: float = 900,
        transport: Callable[[dict[str, Any], float], dict[str, Any]] | None = None,
    ) -> None:
        self.model, self.think, self.num_ctx, self.json_format = model, think, num_ctx, json_format
        self.cache_dir, self.timeout_s = Path(cache_dir), timeout_s
        self.transport = transport or self._http(base_url)

    @staticmethod
    def _http(base_url: str):
        import requests

        url = base_url.rstrip("/") + "/api/chat"

        def send(payload: dict[str, Any], timeout: float) -> dict[str, Any]:
            response = requests.post(url, json=payload, timeout=timeout)
            if response.status_code == 500 and "token repeat limit" in response.text:
                raise JudgeOutputAborted(response.text[:300])  # D-S11-RUN-4
            response.raise_for_status()
            return response.json()

        return send

    def payload(self, user: str) -> dict[str, Any]:
        p: dict[str, Any] = {
            "model": self.model,
            "messages": [{"role": "user", "content": user}],
            "options": {"temperature": 0, "seed": 42, "num_ctx": self.num_ctx},
            "stream": False,
            "keep_alive": "30m",
        }
        if self.json_format:
            p["format"] = "json"
        if self.think is not None:
            p["think"] = self.think
        return p

    def chat(self, user: str) -> dict[str, Any]:
        payload = self.payload(user)
        key = sha256_text(canonical_json(payload))
        path = self.cache_dir / key[:2] / f"{key}.json"
        if path.is_file():
            return {**json.loads(path.read_text(encoding="utf-8")), "cache_hit": True}
        began = time.perf_counter()
        response = self.transport(payload, self.timeout_s)
        message = response.get("message") or {}
        out = {
            "content": message.get("content") or "",
            "thinking": message.get("thinking"),
            "prompt_eval_count": response.get("prompt_eval_count"),
            "eval_count": response.get("eval_count"),
            "seconds": round(time.perf_counter() - began, 3),
        }
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps(out, ensure_ascii=False), encoding="utf-8")
        return {**out, "cache_hit": False}


def judge_prompt(question: str, answer1: str, answer2: str) -> str:
    template = prompt_text(f"{JUDGE_VERSION}.user.txt")
    values = {"query": question, "answer1": answer1, "answer2": answer2}
    return _JUDGE_SLOTS.sub(lambda m: values[m.group(1)], template)  # single pass


def _json_object(text: str) -> dict[str, Any]:
    text = _THINK.sub("", text or "").strip()
    try:
        value = json.loads(text)
    except json.JSONDecodeError:
        start, end = text.find("{"), text.rfind("}")
        if start < 0 or end <= start:
            raise ValueError("no JSON object") from None
        value = json.loads(text[start : end + 1])
    if not isinstance(value, dict):
        raise ValueError("JSON is not an object")
    return value


def parse_judgement(text: str) -> dict[str, int]:
    """{dimension: 1 | 2} for the five PathRAG criteria; raises ValueError when unusable."""
    value = _json_object(text)
    lower = {str(k).strip().lower(): v for k, v in value.items()}
    out: dict[str, int] = {}
    for dim in DIMENSIONS:
        item = lower.get(dim.lower())
        if not isinstance(item, dict):
            raise ValueError(f"missing {dim}")
        winner = next((v for k, v in item.items() if str(k).lower() == "winner"), None)
        w = str(winner or "")
        has1, has2 = "1" in w, "2" in w
        if has1 == has2:
            raise ValueError(f"{dim}: winner {w!r}")
        out[dim] = 1 if has1 else 2
    return out


def stratified_sample(ids: list[str], gold: dict[str, dict[str, Any]], n: int, seed: int = 42) -> list[str]:
    by_type: dict[str, list[str]] = defaultdict(list)
    for q in ids:
        by_type[str(gold.get(q, {}).get("question_type"))].append(q)
    rng = random.Random(seed)
    total = len(ids)
    quotas = {t: max(1, round(n * len(v) / total)) for t, v in sorted(by_type.items())}
    while sum(quotas.values()) > n:
        quotas[max(quotas, key=quotas.get)] -= 1
    while sum(quotas.values()) < n:
        quotas[max(by_type, key=lambda t: len(by_type[t]) - quotas[t])] += 1
    chosen = set()
    for t, members in sorted(by_type.items()):
        chosen.update(rng.sample(sorted(members), min(quotas[t], len(members))))
    return [q for q in ids if q in chosen]


def _answers(long_dir: Path) -> dict[str, dict[str, Any]]:
    return {r["question_id"]: r for r in read_jsonl(Path(long_dir) / "results_long.jsonl")}


def judge_pairwise(
    pathrag_dir: Path,
    sg_dir: Path,
    out_dir: Path,
    questions_path: Path,
    judge: JudgeClient,
    *,
    tag: str,
    ids: list[str] | None = None,
    log: Callable[[str], None] = _log,
) -> dict[str, Any]:
    out_dir = Path(out_dir)
    questions = load_questions(questions_path)
    a, b = _answers(pathrag_dir), _answers(sg_dir)
    common = [q for q in (ids or list(a)) if q in a and q in b]
    rows_path, raw_path = out_dir / f"judge_{tag}.jsonl", out_dir / f"judge_raw_{tag}.jsonl"
    done = {(r["question_id"], r["order"]) for r in read_jsonl(rows_path)}
    write_json(out_dir / f"judge_{tag}_config.json", {
        "judge": judge.model, "think": judge.think, "num_ctx": judge.num_ctx, "temperature": 0,
        "seed": 42, "format_json": judge.json_format, "prompt_version": JUDGE_VERSION,
        "prompt_sha256": prompt_hashes([f"{JUDGE_VERSION}.user.txt"]),
        "prompt_source": "third_party/PathRAG/README.md (Eval Metrics), verbatim",
        "orders": {"AB": "Answer 1 = pathrag", "BA": "Answer 1 = sg_v2"},
        "questions": len(common), "pathrag_dir": str(pathrag_dir), "sg_dir": str(sg_dir),
    })  # fmt: skip
    jobs = [(q, o) for q in common for o in ("AB", "BA") if (q, o) not in done]
    log(f"[judge {tag}] {len(jobs)} calls to run ({len(done)} done, {len(common)} questions)")
    began = time.perf_counter()
    failed = _Failures(f"judge {tag}", log)
    for i, (qid, order) in enumerate(jobs, 1):
        first, second = (a[qid], b[qid]) if order == "AB" else (b[qid], a[qid])
        row: dict[str, Any] = {"question_id": qid, "order": order, "judge": judge.model}
        if first.get("failure_code") or second.get("failure_code") or not (
            first.get("answer_long") and second.get("answer_long")
        ):
            row.update({"status": "ANSWER_MISSING", "winners": None})
            append_jsonl(rows_path, [row])
            continue
        user = judge_prompt(questions[qid], first["answer_long"], second["answer_long"])
        parsed, error, attempts, transport_error = None, None, 0, None
        for attempt in (user, user + "\n\nReturn only the JSON object."):
            attempts += 1
            try:
                reply = judge.chat(attempt)
            except JudgeOutputAborted as exc:  # unusable output, same path as broken JSON (D-S11-RUN-4)
                error = f"aborted: {exc}"[:300]
                append_jsonl(raw_path, [{"question_id": qid, "order": order, "attempt": attempts,
                                         "content": "", "error": error, "cache_hit": False}])  # fmt: skip
                continue
            except Exception as exc:  # noqa: BLE001 - transport error, not a broken JSON (D-S11-RUN-1)
                transport_error = f"{type(exc).__name__}: {exc}"[:300]
                break
            append_jsonl(raw_path, [{"question_id": qid, "order": order, "attempt": attempts, **reply}])
            try:
                parsed = parse_judgement(reply["content"])
                break
            except (ValueError, json.JSONDecodeError) as exc:
                error = str(exc)[:300]
        if transport_error is not None:  # not written, so a rerun calls it again
            if failed.add(f"{qid}/{order}", transport_error):
                break
            continue
        failed.ok()
        if parsed is None:
            row.update({"status": "JUDGE_ERROR", "error": error, "winners": None})
        else:
            names = ("pathrag", "sg_v2") if order == "AB" else ("sg_v2", "pathrag")
            row.update({
                "status": "OK", "attempts": attempts,
                "positions": parsed,  # 1 / 2 as the judge saw them
                "winners": {d: names[p - 1] for d, p in parsed.items()},
            })  # fmt: skip
        append_jsonl(rows_path, [row])
        if i % 20 == 0 or i == len(jobs):
            rate = (time.perf_counter() - began) / i
            log(f"[judge {tag}] {i}/{len(jobs)} ({rate:.1f}s/call, ~{rate * (len(jobs) - i) / 60:.0f} min left)")
    return {"out": str(rows_path), "calls": len(jobs), "failed": failed.n}


# --- metrics --------------------------------------------------------------------------------
def acc_contains(answer_long: str | None, golds: list[str]) -> int:
    text = " " + norm(answer_long) + " "
    return int(any(norm(g) and (" " + norm(g) + " ") in text for g in golds))


def kappa(x: list[Any], y: list[Any]) -> float | None:
    if not x or len(x) != len(y):
        return None
    n = len(x)
    po = sum(1 for a, b in zip(x, y, strict=True) if a == b) / n
    labels = set(x) | set(y)
    pe = sum((x.count(lab) / n) * (y.count(lab) / n) for lab in labels)
    return None if pe == 1 else (po - pe) / (1 - pe)


def _bootstrap_mean(values: list[float], resamples: int = 1000, seed: int = 42) -> list[float] | None:
    if not values:
        return None
    rng = random.Random(seed)
    n = len(values)
    means = sorted(fmean(values[rng.randrange(n)] for _ in range(n)) for _ in range(resamples))
    return [means[int(0.025 * (resamples - 1))], means[int(0.975 * (resamples - 1)) + 1]]


def winrates(rows: list[dict[str, Any]], ids: list[str]) -> dict[str, Any]:
    """PathRAG win rate (average over the two orders) + sign test per dimension."""
    by_q: dict[str, dict[str, dict[str, str]]] = defaultdict(dict)
    status = Counter()
    for r in rows:
        status[r["status"]] += 1
        if r["status"] == "OK":
            by_q[r["question_id"]][r["order"]] = r["winners"]
    full = [q for q in ids if len(by_q.get(q, {})) == 2]
    result: dict[str, Any] = {"questions_scored": len(full), "excluded": len(ids) - len(full),
                              "call_status": dict(status), "dimensions": {}}  # fmt: skip
    p_values = {}
    for d in DIMENSIONS:
        per_order = {
            o: fmean(1.0 if by_q[q][o][d] == "sg_v2" else 0.0 for q in full) if full else None
            for o in ("AB", "BA")
        }
        score = [sum(by_q[q][o][d] == "sg_v2" for o in ("AB", "BA")) / 2 for q in full]
        wins, losses = sum(s == 1.0 for s in score), sum(s == 0.0 for s in score)
        ties = len(score) - wins - losses
        p = _binomial_two_sided(wins, wins + losses) if wins + losses else None
        sg = fmean(score) if score else None
        p_values[d] = p
        result["dimensions"][d] = {
            "sg_v2": sg, "pathrag": None if sg is None else 1 - sg,
            "sg_v2_by_order": per_order, "sg_v2_ci95": _bootstrap_mean(score),
            "sign_test": {"sg_wins": wins, "pathrag_wins": losses, "split": ties, "p": p},
            "consistent": None if not full else fmean(
                1.0 if by_q[q]["AB"][d] == by_q[q]["BA"][d] else 0.0 for q in full
            ),
            "answer1_wins_both": None if not full else fmean(
                1.0 if by_q[q]["AB"][d] == "pathrag" and by_q[q]["BA"][d] == "sg_v2" else 0.0
                for q in full
            ),
            "answer2_wins_both": None if not full else fmean(
                1.0 if by_q[q]["AB"][d] == "sg_v2" and by_q[q]["BA"][d] == "pathrag" else 0.0
                for q in full
            ),
        }  # fmt: skip
    for d, p in holm(p_values).items():
        result["dimensions"][d]["p_holm"] = p
    result["_per_question"] = {q: {d: sum(by_q[q][o][d] == "sg_v2" for o in ("AB", "BA")) / 2
                                   for d in DIMENSIONS} for q in full}  # fmt: skip
    return result


def eval_dual(
    pathrag_dir: Path,
    sg_dir: Path,
    gold_path: Path,
    out_dir: Path,
    *,
    split_file: str | None = None,
    split: str | None = None,
    judge_main: str = "gptoss",
    judge_check: str | None = "gemma3",
    em_runs: dict[str, str] | None = None,
    with_em: bool = True,
) -> dict[str, Any]:
    """``em_runs`` (D-S11-8): {system: run dir}; EM / F1 then come from ``qwen_answer`` of that
    run's results.jsonl (the short-answer runs already reported) instead of extract_short.jsonl.
    ``with_em = False`` (D-S11-9): PathRAG protocol only, no EM / F1 / Acc table, no EM groups."""
    from scigraph.eval.metrics import exact_match, f1_score  # same EM / F1 as the reported runs

    out_dir = Path(out_dir)
    gold = load_gold(gold_path)
    a, b = _answers(pathrag_dir), _answers(sg_dir)
    ids = split_ids(split_file, split) or [q for q in a if q in b]
    ids = [q for q in ids if q in a and q in b]
    ext: dict[str, dict[str, str]] = {}
    for s, d in (("pathrag", pathrag_dir), ("sg_v2", sg_dir)):
        if not with_em:
            ext[s] = {}
        elif em_runs and em_runs.get(s):
            ext[s] = {r["question_id"]: r["qwen_answer"]
                      for r in read_jsonl(Path(em_runs[s]) / "results.jsonl")}  # fmt: skip
        else:
            ext[s] = {r["question_id"]: r["pred_short"] for r in read_jsonl(Path(d) / "extract_short.jsonl")}
    per_q: dict[str, dict[str, Any]] = {}
    for q in ids:
        g = gold[q]
        golds = gold_answers(g)
        row = {"question_type": g.get("question_type"), "yes_no": bool(g.get("is_yes_no"))}
        for s, ans in (("pathrag", a), ("sg_v2", b)):
            pred = ext[s].get(q)
            row[s] = {
                "pred_short": pred,
                "em": None if pred is None else exact_match(pred, golds),
                "f1": None if pred is None else f1_score(pred, golds),
                "unknown": None if pred is None else int(pred == "unknown"),
                "acc": None if row["yes_no"] else acc_contains(ans[q].get("answer_long"), golds),
                "words": ans[q].get("answer_long_words") or words(ans[q].get("answer_long")),
            }
        per_q[q] = row

    def block(qs: list[str]) -> dict[str, Any]:
        out: dict[str, Any] = {"n": len(qs)}
        for m in ("em", "f1", "unknown", "acc"):
            for s in SYSTEMS:
                vals = [per_q[q][s][m] for q in qs if per_q[q][s][m] is not None]
                out[f"{m}_{s}"] = fmean(vals) if vals else None
        both = [q for q in qs if per_q[q]["pathrag"]["em"] is not None and per_q[q]["sg_v2"]["em"] is not None]
        if both:
            out["em_test"] = mcnemar([per_q[q]["pathrag"]["em"] for q in both], [per_q[q]["sg_v2"]["em"] for q in both])
            out["f1_test"] = paired_bootstrap([per_q[q]["pathrag"]["f1"] for q in both], [per_q[q]["sg_v2"]["f1"] for q in both])
        accq = [q for q in qs if per_q[q]["pathrag"]["acc"] is not None]
        if accq:
            out["acc_test"] = mcnemar([per_q[q]["pathrag"]["acc"] for q in accq], [per_q[q]["sg_v2"]["acc"] for q in accq])
        return out

    types = sorted({str(per_q[q]["question_type"]) for q in ids})
    em = {"all": block(ids), **{t: block([q for q in ids if str(per_q[q]["question_type"]) == t]) for t in types}}
    lengths = {s: {"mean_words": fmean(per_q[q][s]["words"] for q in ids) if ids else None,
                   "median_words": median(per_q[q][s]["words"] for q in ids) if ids else None}
               for s in SYSTEMS}  # fmt: skip
    metrics: dict[str, Any] = {"n_questions": len(ids), "em_f1": em if with_em else None,
                               "length": lengths, "judges": {}}  # fmt: skip
    judge_rows = {}
    for tag in [t for t in (judge_main, judge_check) if t]:
        rows = read_jsonl(out_dir / f"judge_{tag}.jsonl")
        if not rows:
            continue
        judge_rows[tag] = rows
        tag_ids = [q for q in ids if q in {r["question_id"] for r in rows}]
        wr = winrates(rows, tag_ids)
        pq = wr.pop("_per_question")
        avg5 = {q: fmean(pq[q].values()) for q in pq}
        groups: dict[str, Any] = {}
        for q, v in avg5.items():
            la, lb = per_q[q]["pathrag"]["words"], per_q[q]["sg_v2"]["words"]
            gap = abs(la - lb) / max(la, lb, 1)
            key = "<20%" if gap < 0.2 else "20-50%" if gap <= 0.5 else ">50%"
            longer = "sg_longer" if lb > la else "pathrag_longer_or_equal"
            groups.setdefault(f"length_gap {key}", []).append(v)
            groups.setdefault(f"longer {longer}", []).append(v)
            ea, eb = per_q[q]["pathrag"]["em"], per_q[q]["sg_v2"]["em"]
            em_group = {(1, 1): "both right", (1, 0): "only PathRAG right",
                        (0, 1): "only SG right", (0, 0): "both wrong"}.get((ea, eb), "no EM")  # fmt: skip
            if with_em:
                groups.setdefault(f"EM {em_group}", []).append(v)
        wr["sg_v2_avg5_by_group"] = {k: {"n": len(v), "sg_v2_avg5": fmean(v)} for k, v in sorted(groups.items())}
        metrics["judges"][tag] = wr
    if len(judge_rows) == 2:
        rows_m, rows_c = (judge_rows[t] for t in (judge_main, judge_check))
        key = lambda r: (r["question_id"], r["order"])  # noqa: E731
        main_ok = {key(r): r["winners"] for r in rows_m if r["status"] == "OK"}
        check_ok = {key(r): r["winners"] for r in rows_c if r["status"] == "OK"}
        common = sorted(set(main_ok) & set(check_ok))
        metrics["judge_agreement"] = {
            "calls": len(common),
            **{d: {"agree": fmean(1.0 if main_ok[k][d] == check_ok[k][d] else 0.0 for k in common) if common else None,
                   "kappa": kappa([main_ok[k][d] for k in common], [check_ok[k][d] for k in common])}
               for d in DIMENSIONS},
        }  # fmt: skip
    write_json(out_dir / "dual_metrics.json", metrics)
    with (out_dir / "per_question_dual.jsonl").open("w", encoding="utf-8") as f:
        for q in ids:
            f.write(json.dumps({"question_id": q, **per_q[q]}, ensure_ascii=False) + "\n")
    (out_dir / "report_dual.md").write_text(render_report(metrics, judge_main, judge_check), encoding="utf-8")
    return {"out": str(out_dir / "report_dual.md"), "questions": len(ids)}


def _pct(x: float | None) -> str:
    return "–" if x is None else f"{100 * x:.1f}%"


def _num(x: float | None, digits: int = 3) -> str:
    return "–" if x is None else f"{x:.{digits}f}"


def render_report(m: dict[str, Any], judge_main: str, judge_check: str | None) -> str:
    out = [f"# 2Wiki: PathRAG vs SciGraph_V2, PathRAG protocol{' + EM/F1' if m.get('em_f1') else ''} ({m['n_questions']} questions)", ""]
    j = m["judges"].get(judge_main)
    if j:
        out += ["## Table 1. Win rate (PathRAG protocol, judge `" + judge_main + "`, two orders averaged)", "",
                "| Dimension | PathRAG | SciGraph_V2 | SG 95% CI | sign test SG/PR/split | p (Holm) |",
                "|---|---|---|---|---|---|"]  # fmt: skip
        for d in DIMENSIONS:
            x = j["dimensions"][d]
            ci = x["sg_v2_ci95"]
            st = x["sign_test"]
            star = " *" if x.get("p_holm") is not None and x["p_holm"] < 0.05 else ""
            out.append(f"| {d} | {_pct(x['pathrag'])} | {_pct(x['sg_v2'])} | "
                       f"{'–' if not ci else _pct(ci[0]) + '–' + _pct(ci[1])} | "
                       f"{st['sg_wins']}/{st['pathrag_wins']}/{st['split']} | {_num(x.get('p_holm'), 4)}{star} |")  # fmt: skip
        out += ["", f"Scored questions: {j['questions_scored']}, excluded: {j['excluded']}, "
                f"call status: {j['call_status']}.", ""]  # fmt: skip
    if m.get("em_f1"):
        out += ["## Table 2. EM / F1 on short answers, Acc-contains on long answers", "",
                "| Group | n | EM PR | EM SG | p (McNemar) | F1 PR | F1 SG | ΔF1 [95% CI] | p (bootstrap) | Acc PR | Acc SG | p Acc (McNemar) | unknown PR | unknown SG |",
                "|---|---|---|---|---|---|---|---|---|---|---|---|---|---|"]  # fmt: skip
        for g, x in m["em_f1"].items():
            f1t = x.get("f1_test") or {}
            ci = f1t.get("ci95")
            out.append(
                f"| {g} | {x['n']} | {_num(x['em_pathrag'])} | {_num(x['em_sg_v2'])} | "
                f"{_num((x.get('em_test') or {}).get('p'), 4)} | {_num(x['f1_pathrag'])} | {_num(x['f1_sg_v2'])} | "
                f"{_num(f1t.get('diff'))} {'' if not ci else f'[{ci[0]:+.3f}; {ci[1]:+.3f}]'} | {_num(f1t.get('p'), 4)} | "
                f"{_num(x['acc_pathrag'])} | {_num(x['acc_sg_v2'])} | {_num((x.get('acc_test') or {}).get('p'), 4)} | "
                f"{_num(x['unknown_pathrag'])} | {_num(x['unknown_sg_v2'])} |"
            )
    out += ["", "## Table 3. Judge reliability", ""]
    lw = m["length"]
    out.append(f"Answer length (words): PathRAG mean {_num(lw['pathrag']['mean_words'], 0)}, median "
               f"{_num(lw['pathrag']['median_words'], 0)}; SciGraph_V2 mean {_num(lw['sg_v2']['mean_words'], 0)}, "
               f"median {_num(lw['sg_v2']['median_words'], 0)}.")  # fmt: skip
    out.append("")
    for tag, j in m["judges"].items():
        out += [f"### `{tag}`", "", "| Dimension | same winner both orders | Answer 1 wins both | Answer 2 wins both |",
                "|---|---|---|---|"]  # fmt: skip
        for d in DIMENSIONS:
            x = j["dimensions"][d]
            out.append(f"| {d} | {_pct(x['consistent'])} | {_pct(x['answer1_wins_both'])} | {_pct(x['answer2_wins_both'])} |")
        out += ["", "SciGraph_V2 win rate averaged over the 5 dimensions, by group (analysis only, not a PathRAG metric):", "",
                "| Group | n | SG avg win rate |", "|---|---|---|"]  # fmt: skip
        for k, v in j["sg_v2_avg5_by_group"].items():
            out.append(f"| {k} | {v['n']} | {_pct(v['sg_v2_avg5'])} |")
        out.append("")
    if "judge_agreement" in m:
        a = m["judge_agreement"]
        out += [f"### Agreement `{judge_main}` vs `{judge_check}` ({a['calls']} calls)", "",
                "| Dimension | agreement | Cohen's κ |", "|---|---|---|"]  # fmt: skip
        for d in DIMENSIONS:
            out.append(f"| {d} | {_pct(a[d]['agree'])} | {_num(a[d]['kappa'])} |")
    return "\n".join(out) + "\n"
