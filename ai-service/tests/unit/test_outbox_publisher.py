from typing import Any, cast
from uuid import UUID, uuid4

import pytest

from scigraphrag.infrastructure.rabbitmq.publisher import OutboxPublisher
from scigraphrag.infrastructure.rabbitmq.topology import (
    EVENT_GRAPH_BUILD_STARTED_ROUTING_KEY,
    EVENT_GRAPH_BUILT_ROUTING_KEY,
    EVENT_PROCESSED_ROUTING_KEY,
)


class FakeStore:
    def __init__(self, events: tuple[dict[str, object], ...]) -> None:
        self.events = events
        self.published: list[UUID] = []

    def pending_events(self, limit: int) -> tuple[dict[str, object], ...]:
        return self.events[:limit]

    def mark_event_published(self, event_id: UUID) -> None:
        self.published.append(event_id)


class FakeExchange:
    def __init__(self) -> None:
        self.messages: list[tuple[bytes, str]] = []

    async def publish(self, message: Any, routing_key: str) -> None:
        self.messages.append((message.body, routing_key))


@pytest.mark.unit
@pytest.mark.asyncio
async def test_publishes_confirmed_outbox_event_before_marking_it_published() -> None:
    event_id = uuid4()
    store = FakeStore(
        (
            {
                "eventId": event_id,
                "messageType": "PAPER_PROCESSED",
                "payload": {"messageType": "PAPER_PROCESSED"},
            },
        )
    )
    exchange = FakeExchange()
    publisher = OutboxPublisher(cast(Any, store), cast(Any, exchange))

    published = await publisher.publish_pending()

    assert published == 1
    assert store.published == [event_id]
    assert exchange.messages == [
        (b'{"messageType":"PAPER_PROCESSED"}', EVENT_PROCESSED_ROUTING_KEY)
    ]


@pytest.mark.unit
@pytest.mark.asyncio
async def test_rejects_unknown_outbox_event_without_marking_it_published() -> None:
    store = FakeStore(
        (
            {
                "eventId": uuid4(),
                "messageType": "UNKNOWN",
                "payload": {},
            },
        )
    )
    publisher = OutboxPublisher(cast(Any, store), cast(Any, FakeExchange()))

    with pytest.raises(ValueError, match="Unsupported Outbox message type"):
        await publisher.publish_pending()

    assert store.published == []


@pytest.mark.unit
@pytest.mark.asyncio
async def test_routes_graph_built_event_to_core_event_contract() -> None:
    event_id = uuid4()
    store = FakeStore(
        (
            {
                "eventId": event_id,
                "messageType": "GRAPH_BUILT",
                "payload": {"messageType": "GRAPH_BUILT"},
            },
        )
    )
    exchange = FakeExchange()

    published = await OutboxPublisher(cast(Any, store), cast(Any, exchange)).publish_pending()

    assert published == 1
    assert store.published == [event_id]
    assert exchange.messages == [(b'{"messageType":"GRAPH_BUILT"}', EVENT_GRAPH_BUILT_ROUTING_KEY)]


@pytest.mark.unit
@pytest.mark.asyncio
async def test_routes_graph_build_started_event_to_core_event_contract() -> None:
    event_id = uuid4()
    store = FakeStore(
        (
            {
                "eventId": event_id,
                "messageType": "GRAPH_BUILD_STARTED",
                "payload": {"messageType": "GRAPH_BUILD_STARTED"},
            },
        )
    )
    exchange = FakeExchange()

    published = await OutboxPublisher(cast(Any, store), cast(Any, exchange)).publish_pending()

    assert published == 1
    assert store.published == [event_id]
    assert exchange.messages == [
        (b'{"messageType":"GRAPH_BUILD_STARTED"}', EVENT_GRAPH_BUILD_STARTED_ROUTING_KEY)
    ]
