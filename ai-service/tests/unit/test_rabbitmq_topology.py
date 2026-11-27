import pytest

from scigraphrag.infrastructure.rabbitmq.topology import (
    RETRY_DELAYS_MS,
    graph_retry_routing_key,
    retry_routing_key,
)


@pytest.mark.unit
def test_approved_retry_schedule_and_routing_keys() -> None:
    assert RETRY_DELAYS_MS == (10_000, 60_000, 300_000)
    assert [retry_routing_key(attempt) for attempt in (1, 2, 3)] == [
        "ai.retry.process-paper.1",
        "ai.retry.process-paper.2",
        "ai.retry.process-paper.3",
    ]
    assert [graph_retry_routing_key(attempt) for attempt in (1, 2, 3)] == [
        "ai.retry.build-graph.1",
        "ai.retry.build-graph.2",
        "ai.retry.build-graph.3",
    ]


@pytest.mark.unit
def test_rejects_unbounded_retry_attempt() -> None:
    with pytest.raises(ValueError):
        retry_routing_key(4)
    with pytest.raises(ValueError):
        graph_retry_routing_key(0)
