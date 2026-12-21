"""Thin paper-processing consumer with classified retry and commit-before-ack."""

import asyncio
import json
import logging
import traceback
from hashlib import sha256
from typing import Protocol, cast

from aio_pika.abc import AbstractIncomingMessage
from pydantic import ValidationError

from scigraphrag.application.dto.processing_message import ProcessingCommand, ProcessingOutcome
from scigraphrag.application.ports.outbound.artifact_store import ArtifactIntegrityError
from scigraphrag.application.ports.outbound.execution_store import (
    ClaimResult,
    ExecutionStore,
    PayloadHashConflictError,
)
from scigraphrag.infrastructure.rabbitmq.publisher import RetryPublisher
from scigraphrag.pipeline.source.artifact import PdfParseError

MAX_MESSAGE_BYTES = 256 * 1024
LOGGER = logging.getLogger(__name__)
_FORBIDDEN_NAMES = frozenset(
    {"authorization", "jwt", "password", "refreshtoken", "otp", "secret", "credential"}
)


class IncomingMessage(Protocol):
    body: bytes
    headers: dict[str, object] | None
    redelivered: bool

    async def ack(self, multiple: bool = False) -> None: ...

    async def reject(self, requeue: bool = False) -> None: ...


class PaperProcessor(Protocol):
    def execute(self, command: ProcessingCommand) -> ProcessingOutcome: ...


class PaperProcessingConsumer:
    def __init__(
        self,
        execution_store: ExecutionStore,
        use_case: PaperProcessor,
        retry_publisher: RetryPublisher,
    ) -> None:
        self._execution_store = execution_store
        self._use_case = use_case
        self._retry_publisher = retry_publisher

    async def __call__(self, message: AbstractIncomingMessage) -> None:
        await self.consume(cast(IncomingMessage, message))

    async def consume(self, message: IncomingMessage) -> None:
        command: ProcessingCommand | None = None
        try:
            command, payload_hash = decode_command(message.body)
            delivery_attempt = _delivery_attempt(message.headers)
            claim = await asyncio.to_thread(
                self._execution_store.claim,
                command,
                payload_hash,
                redelivered=message.redelivered,
                delivery_attempt=delivery_attempt,
            )
        except (ValidationError, ValueError, UnicodeDecodeError, json.JSONDecodeError):
            LOGGER.warning("Rejecting malformed paper-processing command")
            await message.reject(requeue=False)
            return
        except PayloadHashConflictError:
            LOGGER.error(
                "Rejecting conflicting paper-processing command message_id=%s correlation_id=%s",
                command.messageId if command else None,
                command.correlationId if command else None,
            )
            await message.reject(requeue=False)
            return

        if claim is ClaimResult.COMPLETED:
            await message.ack()
            return
        if claim is ClaimResult.IN_PROGRESS:
            LOGGER.info(
                "Acknowledging duplicate in-progress command message_id=%s processing_run_id=%s",
                command.messageId,
                command.data.processingRunId,
            )
            await message.ack()
            return
        if claim is ClaimResult.DEAD_LETTER_PENDING:
            await message.reject(requeue=False)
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
        except Exception as error:
            site = traceback.extract_tb(error.__traceback__)[-1]
            LOGGER.error(
                "Paper-processing attempt failed processing_run_id=%s "
                "error_type=%s error_site=%s:%s",
                command.data.processingRunId,
                type(error).__name__,
                site.filename.rsplit("/", 1)[-1],
                site.lineno,
            )
            await self._route_transient(message, command)
            return
        await message.ack()

    async def _route_transient(self, message: IncomingMessage, command: ProcessingCommand) -> None:
        headers = dict(message.headers or {})
        attempt = _delivery_attempt(headers)
        if attempt < 3:
            next_attempt = attempt + 1
            await asyncio.to_thread(
                self._execution_store.defer_retry,
                command,
                attempt=next_attempt,
            )
            await self._retry_publisher.retry(message.body, headers, next_attempt)
            LOGGER.warning(
                "Deferred transient paper-processing failure message_id=%s "
                "processing_run_id=%s retry_attempt=%s",
                command.messageId,
                command.data.processingRunId,
                next_attempt,
            )
            await message.ack()
        else:
            await asyncio.to_thread(self._execution_store.fail_after_retries, command)
            LOGGER.error(
                "Paper-processing retry schedule exhausted message_id=%s processing_run_id=%s",
                command.messageId,
                command.data.processingRunId,
            )
            await message.reject(requeue=False)


def _delivery_attempt(headers: dict[str, object] | None) -> int:
    value = (headers or {}).get("x-scigraphrag-attempt", 0)
    if not isinstance(value, int) or isinstance(value, bool) or value not in range(0, 4):
        raise ValueError("invalid retry attempt header")
    return value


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
