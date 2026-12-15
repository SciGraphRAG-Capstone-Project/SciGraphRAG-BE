"""One Online LLM call (Q2, Q3, Q8, B-1) with its log rows, tokens and time (spec 00 section 7)."""

from __future__ import annotations

import json
import re
import time
from dataclasses import dataclass, field
from typing import Any

from scigraph.ids import canonical_json, sha256_text
from scigraph.llm.ollama_client import OllamaClient

_PLACEHOLDER = re.compile(r"\{([a-z_]+)\}")


def fill(template: str, **values: str) -> str:
    """Single-pass placeholder substitution; braces of other text (JSON, examples) stay as is."""
    return _PLACEHOLDER.sub(lambda m: values.get(m.group(1), m.group(0)), template)


@dataclass
class CallInfo:
    stage: str
    prompt_version: str
    system: str
    user: str
    ok: bool
    error_code: str | None
    raw_output: str | None
    parsed: Any
    prompt_tokens: int
    output_tokens: int
    seconds: float
    logs: list[dict[str, Any]] = field(default_factory=list)

    @property
    def prompt_sha256(self) -> str:
        return sha256_text(canonical_json([self.system, self.user]))

    def trace(self) -> dict[str, Any]:
        return {
            "stage": self.stage,
            "prompt_version": self.prompt_version,
            "prompt_sha256": self.prompt_sha256,
            "raw_output": self.raw_output,
            "ok": self.ok,
            "error_code": self.error_code,
            "prompt_tokens": self.prompt_tokens,
            "output_tokens": self.output_tokens,
            "seconds": round(self.seconds, 3),
        }


def _as_object(value: Any) -> dict[str, Any]:
    if not isinstance(value, dict):
        raise ValueError("the JSON output is not an object")
    return value


def _finish(stage, version, system, user, result, started, question_id) -> CallInfo:
    logs = [{**row, "question_id": question_id, "stage": stage} for row in result.logs]
    raw = next((row.get("raw_output") for row in reversed(logs) if row.get("raw_output")), None)
    return CallInfo(
        stage=stage,
        prompt_version=version,
        system=system,
        user=user,
        ok=result.ok,
        error_code=result.error_code,
        raw_output=raw,
        parsed=result.parsed,
        prompt_tokens=sum(int(row.get("prompt_eval_count") or 0) for row in logs),
        output_tokens=sum(int(row.get("eval_count") or 0) for row in logs),
        seconds=time.perf_counter() - started,
        logs=logs,
    )


def call_json(
    client: OllamaClient,
    *,
    stage: str,
    question_id: str,
    prompt_version: str,
    system: str,
    user: str,
    max_retries: int | None,
) -> CallInfo:
    started = time.perf_counter()
    result = client.call_json(
        stage=stage,
        chunk_id=question_id,
        prompt_version=prompt_version,
        system=system,
        user=user,
        validate=_as_object,
        max_retries=max_retries,
    )
    return _finish(stage, prompt_version, system, user, result, started, question_id)


def call_text(
    client: OllamaClient,
    *,
    stage: str,
    question_id: str,
    prompt_version: str,
    system: str,
    user: str,
) -> CallInfo:
    started = time.perf_counter()
    result = client.call_text(
        stage=stage, chunk_id=question_id, prompt_version=prompt_version, system=system, user=user
    )
    info = _finish(stage, prompt_version, system, user, result, started, question_id)
    if result.ok:
        info.raw_output = result.parsed["text"]
    return info


def parse_json_object(raw: str | None) -> dict[str, Any] | None:
    if raw is None:
        return None
    try:
        value = json.loads(raw)
    except json.JSONDecodeError:
        return None
    return value if isinstance(value, dict) else None
