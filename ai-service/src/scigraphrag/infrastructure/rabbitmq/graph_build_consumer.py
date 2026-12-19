"""Durable graph-build consumer with bounded retry and result Outbox."""

import asyncio
import json
import logging
from hashlib import sha256
from typing import Protocol, cast
from uuid import uuid4

from aio_pika.abc import AbstractIncomingMessage
from pydantic import ValidationError

from scigraphrag.application.dto.graph_build_message import GraphBuildCommand, GraphBuildOutcome
from scigraphrag.application.ports.outbound.artifact_store import ArtifactIntegrityError
from scigraphrag.application.ports.outbound.execution_store import ClaimResult
from scigraphrag.application.ports.outbound.model_provider import PermanentModelProviderError
from scigraphrag.infrastructure.neo4j.graph_build_store import (
    GraphBuildPayloadConflictError,
    Neo4jGraphBuildStore,
)
from scigraphrag.infrastructure.neo4j.graph_importer import GraphImportConflictError
from scigraphrag.infrastructure.rabbitmq.consumer import IncomingMessage, _delivery_attempt


class GraphRetryPublisher(Protocol):
    async def retry(self, body: bytes, headers: dict[str, object], attempt: int) -> None: ...

    async def retry_in_progress(self, body: bytes, headers: dict[str, object]) -> None: ...


LOGGER = logging.getLogger(__name__)
MAX_MESSAGE_BYTES = 256 * 1024


class GraphBuilder(Protocol):
    def execute(self, command: GraphBuildCommand) -> GraphBuildOutcome: ...


class GraphBuildConsumer:
    def __init__(
        self,
        store: Neo4jGraphBuildStore,
        use_case: GraphBuilder,
        retry_publisher: GraphRetryPublisher,
    ) -> None:
        self._store = store
        self._use_case = use_case
        self._retry_publisher = retry_publisher

    async def __call__(self, message: AbstractIncomingMessage) -> None:
        await self.consume(cast(IncomingMessage, message))

    async def consume(self, message: IncomingMessage) -> None:
        command: GraphBuildCommand | None = None
        owner = str(uuid4())
        try:
            command, payload_hash = decode_graph_build(message.body)
            claim = await asyncio.to_thread(self._store.claim, command, payload_hash, owner)
        except (ValidationError, ValueError, UnicodeDecodeError, json.JSONDecodeError):
            LOGGER.warning("Rejecting malformed graph-build command")
            await message.reject(requeue=False)
            return
        except GraphBuildPayloadConflictError:
            LOGGER.error("Rejecting conflicting graph-build command")
            await message.reject(requeue=False)
            return
        if claim is ClaimResult.IN_PROGRESS:
            await self._retry_publisher.retry_in_progress(message.body, dict(message.headers or {}))
            await message.ack()
            return
        if claim is not ClaimResult.CLAIMED:
            await message.ack()
            return
        heartbeat = asyncio.create_task(self._heartbeat(command, owner))
        try:
            await asyncio.to_thread(self._store.mark_started, command, owner)
            outcome = await asyncio.to_thread(self._use_case.execute, command)
            await asyncio.to_thread(self._store.complete, command, outcome, owner)
        except (
            ArtifactIntegrityError,
            GraphImportConflictError,
            PermanentModelProviderError,
            ValidationError,
            ValueError,
        ) as error:
            LOGGER.exception(
                "Graph-build operation failed permanently for build %s (%s)",
                command.data.buildId,
                type(error).__name__,
            )
            await asyncio.to_thread(self._store.fail, command, type(error).__name__, owner)
            await message.ack()
            return
        except Exception:
            LOGGER.exception(
                "Graph-build operation failed transiently for build %s", command.data.buildId
            )
            attempt = _delivery_attempt(message.headers)
            if attempt < 3:
                next_attempt = attempt + 1
                await self._retry_publisher.retry(
                    message.body, dict(message.headers or {}), next_attempt
                )
                await asyncio.to_thread(self._store.defer_retry, command, owner)
                await message.ack()
            else:
                await asyncio.to_thread(self._store.fail, command, "RETRY_EXHAUSTED", owner)
                await message.reject(requeue=False)
            return
        finally:
            heartbeat.cancel()
            try:
                await heartbeat
            except asyncio.CancelledError:
                pass
        await message.ack()

    async def _heartbeat(self, command: GraphBuildCommand, owner: str) -> None:
        while True:
            await asyncio.sleep(60)
            try:
                active = await asyncio.to_thread(self._store.heartbeat, command, owner)
                if not active:
                    LOGGER.error("Lost graph-build lease for %s", command.data.buildId)
                    return
            except Exception:
                LOGGER.exception("Could not refresh graph-build lease for %s", command.data.buildId)


def decode_graph_build(body: bytes) -> tuple[GraphBuildCommand, str]:
    if not body or len(body) > MAX_MESSAGE_BYTES:
        raise ValueError("graph-build message is empty or too large")
    value = json.loads(body.decode("utf-8"))
    if not isinstance(value, dict):
        raise ValueError("graph-build message must be an object")
    canonical = json.dumps(
        value, ensure_ascii=False, separators=(",", ":"), sort_keys=True
    ).encode()
    return GraphBuildCommand.model_validate(value), sha256(canonical).hexdigest()
