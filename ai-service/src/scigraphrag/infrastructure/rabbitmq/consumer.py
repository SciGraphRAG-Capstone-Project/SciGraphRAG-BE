"""Thin paper-processing consumer with classified retry and commit-before-ack."""

import asyncio
import json
from hashlib import sha256
from typing import Protocol, cast

from aio_pika.abc import AbstractIncomingMessage
from pydantic import ValidationError

from scigraphrag.application.dto.processing_message import ProcessingCommand
from scigraphrag.application.ports.outbound.artifact_store import ArtifactIntegrityError
from scigraphrag.application.ports.outbound.execution_store import (
    ClaimResult,
    ExecutionStore,
    PayloadHashConflictError,
)
from scigraphrag.application.use_cases.process_paper import ProcessPaper
from scigraphrag.infrastructure.rabbitmq.publisher import RetryPublisher
from scigraphrag.pipeline.source.artifact import PdfParseError

MAX_MESSAGE_BYTES = 256 * 1024
_FORBIDDEN_NAMES = frozenset(
    {"authorization", "jwt", "password", "refreshtoken", "otp", "secret", "credential"}
)


class IncomingMessage(Protocol):
    body: bytes
    headers: dict[str, object] | None

    async def ack(self, multiple: bool = False) -> None: ...

    async def reject(self, requeue: bool = False) -> None: ...


class PaperProcessingConsumer:
    def __init__(
        self,
        execution_store: ExecutionStore,
        use_case: ProcessPaper,
        retry_publisher: RetryPublisher,
    ) -> None:
        self._execution_store = execution_store
        self._use_case = use_case
        self._retry_publisher = retry_publisher

    async def __call__(self, message: AbstractIncomingMessage) -> None:
        await self.consume(cast(IncomingMessage, message))

    async def consume(self, message: IncomingMessage) -> None:
        try:
            command, payload_hash = decode_command(message.body)
            claim = await asyncio.to_thread(self._execution_store.claim, command, payload_hash)
        except (ValidationError, ValueError, UnicodeDecodeError, json.JSONDecodeError):
            await message.reject(requeue=False)
            return
        except PayloadHashConflictError:
            await message.reject(requeue=False)
            return

        if claim is ClaimResult.COMPLETED:
            await message.ack()
            return

        try:
            outcome = await asyncio.to_thread(self._use_case.execute, command)
            await asyncio.to_thread(self._execution_store.complete, command, outcome)
        except (PdfParseError, ArtifactIntegrityError) as error:
            await asyncio.to_thread(
                self._execution_store.fail_permanently,
                command,
                code=type(error).__name__,
                detail=str(error),
            )
            await message.ack()
            return
        except Exception:
            await self._route_transient(message)
            return
        await message.ack()

    async def _route_transient(self, message: IncomingMessage) -> None:
        headers = dict(message.headers or {})
        attempt_value = headers.get("x-scigraphrag-attempt", 0)
        attempt = attempt_value if isinstance(attempt_value, int) else 0
        if attempt < 3:
            await self._retry_publisher.retry(message.body, headers, attempt + 1)
        else:
            await self._retry_publisher.dead_letter(message.body, headers)
        await message.ack()


def decode_command(body: bytes) -> tuple[ProcessingCommand, str]:
    if not body or len(body) > MAX_MESSAGE_BYTES:
        raise ValueError("message body is empty or exceeds the approved size")
    value = json.loads(body.decode("utf-8"))
    if not isinstance(value, dict):
        raise ValueError("message must be a JSON object")
    _reject_forbidden_fields(value)
    canonical = json.dumps(value, ensure_ascii=False, separators=(",", ":"), sort_keys=True).encode(
        "utf-8"
    )
    return ProcessingCommand.model_validate(value), sha256(canonical).hexdigest()


def _reject_forbidden_fields(value: object) -> None:
    if isinstance(value, dict):
        for key, item in value.items():
            normalized = "".join(character for character in key.casefold() if character.isalnum())
            if normalized in _FORBIDDEN_NAMES:
                raise ValueError("message contains a forbidden field")
            _reject_forbidden_fields(item)
    elif isinstance(value, list):
        for item in value:
            _reject_forbidden_fields(item)
