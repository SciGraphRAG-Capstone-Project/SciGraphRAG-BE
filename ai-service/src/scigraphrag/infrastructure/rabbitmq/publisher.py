"""Confirmed publishers for retry, DLQ and durable result Outbox events."""

import asyncio
import json
from typing import Any, Protocol, cast
from uuid import UUID

import aio_pika
from aio_pika.abc import AbstractExchange

from scigraphrag.application.ports.outbound.execution_store import ExecutionStore
from scigraphrag.infrastructure.rabbitmq.topology import (
    EVENT_FAILED_ROUTING_KEY,
    EVENT_PROCESSED_ROUTING_KEY,
    PROCESS_ROUTING_KEY,
    retry_routing_key,
)


class RetryPublisher(Protocol):
    async def retry(self, body: bytes, headers: dict[str, object], attempt: int) -> None: ...

    async def dead_letter(self, body: bytes, headers: dict[str, object]) -> None: ...


class RabbitRetryPublisher:
    def __init__(self, retry_exchange: AbstractExchange, dlx: AbstractExchange) -> None:
        self._retry_exchange = retry_exchange
        self._dlx = dlx

    async def retry(self, body: bytes, headers: dict[str, object], attempt: int) -> None:
        updated = {**headers, "x-scigraphrag-attempt": attempt}
        await self._retry_exchange.publish(_persistent(body, updated), retry_routing_key(attempt))

    async def dead_letter(self, body: bytes, headers: dict[str, object]) -> None:
        await self._dlx.publish(_persistent(body, headers), PROCESS_ROUTING_KEY)


class OutboxPublisher:
    def __init__(self, store: ExecutionStore, exchange: AbstractExchange) -> None:
        self._store = store
        self._exchange = exchange

    async def publish_pending(self, limit: int = 50) -> int:
        events = await asyncio.to_thread(self._store.pending_events, limit)
        for event in events:
            event_id = event["eventId"]
            if not isinstance(event_id, UUID):
                raise TypeError("Outbox eventId must be a UUID")
            message_type = event["messageType"]
            routing_key = (
                EVENT_PROCESSED_ROUTING_KEY
                if message_type == "PAPER_PROCESSED"
                else EVENT_FAILED_ROUTING_KEY
            )
            body = json.dumps(
                event["payload"], ensure_ascii=False, separators=(",", ":"), sort_keys=True
            ).encode("utf-8")
            await self._exchange.publish(_persistent(body, {}), routing_key)
            await asyncio.to_thread(self._store.mark_event_published, event_id)
        return len(events)


def _persistent(body: bytes, headers: dict[str, object]) -> aio_pika.Message:
    return aio_pika.Message(
        body=body,
        content_type="application/json",
        content_encoding="utf-8",
        delivery_mode=aio_pika.DeliveryMode.PERSISTENT,
        headers=cast(Any, headers),
    )
