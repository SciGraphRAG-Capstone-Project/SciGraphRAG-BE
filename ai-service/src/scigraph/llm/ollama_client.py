"""Ollama chat client with response cache, bounded retries and token accounting (spec 5).

Ported from TuanHV ``extraction/ollama.py::OllamaClient.generate_json`` (JSON mode, transient
retry after a pause, file cache) and changed to ``/api/chat`` with token counts per call.
"""

from __future__ import annotations

import json
import threading
import time
from collections.abc import Callable
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

from scigraph.config import LLMSection
from scigraph.ids import canonical_json, sha256_text
from scigraph.io.atomic import write_text_atomic

RETRY_SUFFIX = "Your previous answer was not valid JSON for the schema. Return JSON only."
_PAYLOAD_ORDER = ["model", "messages", "format", "options", "stream", "think", "keep_alive"]
TRANSIENT_RETRY_DELAY_S = 2.0

Transport = Callable[[dict[str, Any], float], dict[str, Any]]


class TransientLLMError(Exception):
    """Timeout, network failure or an empty reply: worth one more request."""


class InvalidLLMOutput(Exception):
    """The model produced unusable output (Ollama aborted a repeating generation): D-LLM-3."""


def http_transport(base_url: str) -> Transport:
    import requests

    url = base_url.rstrip("/") + "/api/chat"

    def send(payload: dict[str, Any], timeout: float) -> dict[str, Any]:
        try:
            response = requests.post(url, json=payload, timeout=timeout)
        except requests.RequestException as exc:  # timeouts and connection errors
            raise TransientLLMError(f"{type(exc).__name__}: {exc}") from exc
        if response.status_code >= 500:
            if "repeat limit" in response.text:
                raise InvalidLLMOutput(f"HTTP {response.status_code}: {response.text[:200]}")
            raise TransientLLMError(f"HTTP {response.status_code}: {response.text[:200]}")
        response.raise_for_status()
        return response.json()

    return send


@dataclass
class LLMResult:
    parsed: dict[str, Any] | None
    ok: bool
    error_code: str | None
    error_message: str | None
    logs: list[dict[str, Any]] = field(default_factory=list)


@dataclass
class LLMStats:
    calls: dict[str, int] = field(default_factory=dict)
    cache_hits: int = 0
    retries: int = 0
    transient_retries: int = 0
    prompt_tokens: int = 0
    output_tokens: int = 0
    eval_ns: int = 0


class OllamaClient:
    def __init__(
        self,
        config: LLMSection,
        *,
        cache_dir: Path | None,
        transport: Transport | None = None,
        sleep: Callable[[float], None] = time.sleep,
    ) -> None:
        self.config = config
        self.cache_dir = cache_dir
        self.transport = transport or http_transport(config.base_url)
        self.sleep = sleep
        self.stats = LLMStats()
        self._lock = threading.Lock()

    # --- cache -----------------------------------------------------------------------------
    def cache_key(self, prompt_version: str, system: str, user: str, fmt: str = "json") -> str:
        c = self.config
        parts: list[Any] = [
            c.model,
            prompt_version,
            system,
            user,
            c.temperature,
            c.seed,
            c.num_ctx,
            c.think,
        ]
        if fmt != "json":  # Online Q8 asks for plain text; JSON keys stay as before (Offline cache)
            parts.append(fmt)
        return sha256_text(canonical_json(parts))

    def _cache_path(self, key: str) -> Path | None:
        return None if self.cache_dir is None else self.cache_dir / key[:2] / f"{key}.json"

    def _read_cache(self, key: str) -> dict[str, Any] | None:
        path = self._cache_path(key)
        if path is None or not path.is_file():
            return None
        try:
            value = json.loads(path.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError):
            return None
        return value if isinstance(value, dict) else None

    def _write_cache(self, key: str, response: dict[str, Any]) -> None:
        path = self._cache_path(key)
        if path is not None:
            write_text_atomic(path, canonical_json(response))

    # --- request ---------------------------------------------------------------------------
    def _payload(self, system: str, user: str, fmt: str = "json") -> dict[str, Any]:
        c = self.config
        messages = [{"role": "system", "content": system}] if system else []
        messages.append({"role": "user", "content": user})  # an empty system prompt is left out
        payload: dict[str, Any] = {
            "model": c.model,
            "messages": messages,
            "options": {"temperature": c.temperature, "seed": c.seed, "num_ctx": c.num_ctx},
            "stream": False,
            "think": c.think,
            "keep_alive": "30m",
        }
        if fmt == "json":
            payload["format"] = "json"
        return {key: payload[key] for key in sorted(payload, key=_PAYLOAD_ORDER.index)}

    def _send(self, payload: dict[str, Any]) -> dict[str, Any]:
        """One request, retried once after 2 s on timeout, network error or empty content."""
        for transient_attempt in range(2):
            try:
                response = self.transport(payload, float(self.config.timeout_s))
                content = (response.get("message") or {}).get("content")
                if not isinstance(content, str) or not content.strip():
                    raise TransientLLMError(
                        f"empty response (done_reason={response.get('done_reason')!r})"
                    )
                return {
                    "content": content,
                    "prompt_eval_count": int(response.get("prompt_eval_count") or 0),
                    "eval_count": int(response.get("eval_count") or 0),
                    "eval_duration": int(response.get("eval_duration") or 0),
                    "total_duration": int(response.get("total_duration") or 0),
                    "done_reason": response.get("done_reason"),
                }
            except TransientLLMError:
                if transient_attempt == 1:
                    raise
                with self._lock:
                    self.stats.transient_retries += 1
                self.sleep(TRANSIENT_RETRY_DELAY_S)
        raise AssertionError("unreachable")

    def call_json(
        self,
        *,
        stage: str,
        chunk_id: str,
        prompt_version: str,
        system: str,
        user: str,
        validate: Callable[[Any], dict[str, Any]],
        max_retries: int | None = None,
    ) -> LLMResult:
        """Call the model and validate its JSON; never raises for model or network errors.

        ``max_retries`` overrides ``llm.max_retries_invalid_json`` (Online Q2 uses 0: its repair
        call belongs to Q3)."""
        with self._lock:
            self.stats.calls[stage] = self.stats.calls.get(stage, 0) + 1
        logs: list[dict[str, Any]] = []
        retries = self.config.max_retries_invalid_json if max_retries is None else max_retries
        attempts = 1 + retries
        user_text = user
        last_error = ""
        for attempt in range(1, attempts + 1):
            if attempt > 1:
                with self._lock:
                    self.stats.retries += 1
            key = self.cache_key(prompt_version, system, user_text)
            response = self._read_cache(key)
            cache_hit = response is not None
            if response is None:
                try:
                    response = self._send(self._payload(system, user_text))
                except TransientLLMError as exc:
                    logs.append(
                        self._log(
                            stage,
                            chunk_id,
                            prompt_version,
                            key,
                            False,
                            attempt,
                            None,
                            False,
                            f"LLM_CALL_FAILED: {exc}",
                        )
                    )
                    return LLMResult(None, False, "LLM_CALL_FAILED", str(exc), logs)
                except InvalidLLMOutput as exc:
                    # Same path as invalid JSON: not cached, retried with the JSON reminder.
                    last_error = f"InvalidLLMOutput: {exc}"
                    logs.append(
                        self._log(
                            stage,
                            chunk_id,
                            prompt_version,
                            key,
                            False,
                            attempt,
                            None,
                            False,
                            last_error,
                        )
                    )
                    user_text = user + "\n\n" + RETRY_SUFFIX
                    continue
                self._write_cache(key, response)
            with self._lock:
                self.stats.cache_hits += int(cache_hit)
                if not cache_hit:
                    self.stats.prompt_tokens += int(response.get("prompt_eval_count") or 0)
                    self.stats.output_tokens += int(response.get("eval_count") or 0)
                    self.stats.eval_ns += int(response.get("eval_duration") or 0)
            parsed: dict[str, Any] | None = None
            try:
                parsed = validate(json.loads(response["content"]))
                error = None
            except (json.JSONDecodeError, ValueError, TypeError, KeyError) as exc:
                error = f"{type(exc).__name__}: {exc}"
                last_error = error
            logs.append(
                self._log(
                    stage,
                    chunk_id,
                    prompt_version,
                    key,
                    cache_hit,
                    attempt,
                    response,
                    error is None,
                    error,
                )
            )
            if parsed is not None:
                return LLMResult(parsed, True, None, None, logs)
            user_text = user + "\n\n" + RETRY_SUFFIX
        return LLMResult(None, False, "LLM_INVALID_JSON", last_error, logs)

    def call_text(
        self, *, stage: str, chunk_id: str, prompt_version: str, system: str, user: str
    ) -> LLMResult:
        """One plain-text call (no ``format = "json"``), cached like the JSON calls.

        ``parsed`` is ``{"text": content}``. Network errors (after the one transient retry) and
        aborted generations give ``LLM_CALL_FAILED``; nothing raises."""
        with self._lock:
            self.stats.calls[stage] = self.stats.calls.get(stage, 0) + 1
        key = self.cache_key(prompt_version, system, user, fmt="text")
        response = self._read_cache(key)
        cache_hit = response is not None
        if response is None:
            try:
                response = self._send(self._payload(system, user, fmt="text"))
            except (TransientLLMError, InvalidLLMOutput) as exc:
                log = self._log(
                    stage,
                    chunk_id,
                    prompt_version,
                    key,
                    False,
                    1,
                    None,
                    False,
                    f"LLM_CALL_FAILED: {exc}",
                )
                return LLMResult(None, False, "LLM_CALL_FAILED", str(exc), [log])
            self._write_cache(key, response)
        with self._lock:
            self.stats.cache_hits += int(cache_hit)
            if not cache_hit:
                self.stats.prompt_tokens += int(response.get("prompt_eval_count") or 0)
                self.stats.output_tokens += int(response.get("eval_count") or 0)
                self.stats.eval_ns += int(response.get("eval_duration") or 0)
        log = self._log(stage, chunk_id, prompt_version, key, cache_hit, 1, response, True, None)
        return LLMResult({"text": response["content"]}, True, None, None, [log])

    def call_chat(
        self,
        *,
        stage: str,
        chunk_id: str,
        prompt_version: str,
        messages: list[dict[str, str]],
        json_format: bool = False,
    ) -> LLMResult:
        """One call with a whole message list (system, history, user), cached like the others.

        Used by the original PathRAG wrapper (Online spec 07): its gleaning calls send history
        messages and its keyword call asks ``format = "json"`` without a schema check. ``parsed``
        is ``{"text": content}``; nothing raises."""
        with self._lock:
            self.stats.calls[stage] = self.stats.calls.get(stage, 0) + 1
        fmt = "json" if json_format else "text"
        c = self.config
        key = sha256_text(
            canonical_json(
                [c.model, prompt_version, messages, c.temperature, c.seed, c.num_ctx, c.think, fmt]
            )
        )
        response = self._read_cache(key)
        cache_hit = response is not None
        if response is None:
            payload: dict[str, Any] = {
                "model": c.model,
                "messages": messages,
                "options": {"temperature": c.temperature, "seed": c.seed, "num_ctx": c.num_ctx},
                "stream": False,
                "think": c.think,
                "keep_alive": "30m",
            }
            if json_format:
                payload["format"] = "json"
            payload = {k: payload[k] for k in sorted(payload, key=_PAYLOAD_ORDER.index)}
            try:
                response = self._send(payload)
            except (TransientLLMError, InvalidLLMOutput) as exc:
                log = self._log(
                    stage, chunk_id, prompt_version, key, False, 1, None, False,
                    f"LLM_CALL_FAILED: {exc}",
                )  # fmt: skip
                return LLMResult(None, False, "LLM_CALL_FAILED", str(exc), [log])
            self._write_cache(key, response)
        with self._lock:
            self.stats.cache_hits += int(cache_hit)
            if not cache_hit:
                self.stats.prompt_tokens += int(response.get("prompt_eval_count") or 0)
                self.stats.output_tokens += int(response.get("eval_count") or 0)
                self.stats.eval_ns += int(response.get("eval_duration") or 0)
        log = self._log(stage, chunk_id, prompt_version, key, cache_hit, 1, response, True, None)
        return LLMResult({"text": response["content"]}, True, None, None, [log])

    @staticmethod
    def _log(
        stage: str,
        chunk_id: str,
        prompt_version: str,
        key: str,
        cache_hit: bool,
        attempt: int,
        response: dict[str, Any] | None,
        parse_ok: bool,
        error: str | None,
    ) -> dict[str, Any]:
        response = response or {}
        return {
            "stage": stage,
            "chunk_id": chunk_id,
            "prompt_version": prompt_version,
            "cache_key": key,
            "cache_hit": cache_hit,
            "attempt": attempt,
            "prompt_eval_count": response.get("prompt_eval_count"),
            "eval_count": response.get("eval_count"),
            "eval_duration_ns": response.get("eval_duration"),
            "total_duration_ns": response.get("total_duration"),
            "done_reason": response.get("done_reason"),
            "raw_output": response.get("content"),
            "parse_ok": parse_ok,
            "error": error,
        }

    def summary(self) -> dict[str, Any]:
        s = self.stats
        return {
            "k3_calls": s.calls.get("k3_ner", 0),
            "k4_calls": s.calls.get("k4_openie", 0),
            "cache_hits": s.cache_hits,
            "retries": s.retries,
            "transient_retries": s.transient_retries,
            "prompt_tokens": s.prompt_tokens,
            "output_tokens": s.output_tokens,
            "eval_seconds": round(s.eval_ns / 1e9, 6),
        }
