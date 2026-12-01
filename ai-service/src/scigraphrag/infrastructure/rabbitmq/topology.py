"""Approved paper-processing RabbitMQ topology and retry schedule."""

from dataclasses import dataclass

import aio_pika
from aio_pika.abc import AbstractChannel, AbstractExchange, AbstractQueue

TASK_EXCHANGE = "ai.tasks.exchange"
EVENT_EXCHANGE = "ai.events.exchange"
RETRY_EXCHANGE = "ai.retry.exchange"
DEAD_LETTER_EXCHANGE = "platform.dlx"
PROCESS_ROUTING_KEY = "ai.task.process-paper"
BUILD_GRAPH_ROUTING_KEY = "ai.task.build-graph"
EVENT_PROCESSED_ROUTING_KEY = "ai.event.paper-processed"
EVENT_GRAPH_BUILT_ROUTING_KEY = "ai.event.graph-built"
EVENT_GRAPH_BUILD_STARTED_ROUTING_KEY = "ai.event.graph-build-started"
EVENT_FAILED_ROUTING_KEY = "ai.event.operation-failed"
PROCESS_QUEUE = "ai.worker.process-paper"
PROCESS_DLQ = "ai.worker.process-paper.dlq"
BUILD_GRAPH_QUEUE = "ai.worker.build-graph"
BUILD_GRAPH_DLQ = "ai.worker.build-graph.dlq"
RETRY_DELAYS_MS = (10_000, 60_000, 300_000)


@dataclass(frozen=True, slots=True)
class PaperProcessingTopology:
    task_exchange: AbstractExchange
    event_exchange: AbstractExchange
    retry_exchange: AbstractExchange
    dead_letter_exchange: AbstractExchange
    process_queue: AbstractQueue
    process_dlq: AbstractQueue
    build_graph_queue: AbstractQueue
    build_graph_dlq: AbstractQueue


async def declare_topology(channel: AbstractChannel) -> PaperProcessingTopology:
    task_exchange = await channel.declare_exchange(
        TASK_EXCHANGE, aio_pika.ExchangeType.DIRECT, durable=True
    )
    event_exchange = await channel.declare_exchange(
        EVENT_EXCHANGE, aio_pika.ExchangeType.DIRECT, durable=True
    )
    retry_exchange = await channel.declare_exchange(
        RETRY_EXCHANGE, aio_pika.ExchangeType.DIRECT, durable=True
    )
    dead_letter_exchange = await channel.declare_exchange(
        DEAD_LETTER_EXCHANGE, aio_pika.ExchangeType.DIRECT, durable=True
    )
    process_queue = await channel.declare_queue(
        PROCESS_QUEUE,
        durable=True,
        arguments={
            "x-dead-letter-exchange": DEAD_LETTER_EXCHANGE,
            "x-dead-letter-routing-key": PROCESS_ROUTING_KEY,
        },
    )
    await process_queue.bind(task_exchange, PROCESS_ROUTING_KEY)
    process_dlq = await channel.declare_queue(PROCESS_DLQ, durable=True)
    await process_dlq.bind(dead_letter_exchange, PROCESS_ROUTING_KEY)
    build_graph_queue = await channel.declare_queue(
        BUILD_GRAPH_QUEUE,
        durable=True,
        arguments={
            "x-dead-letter-exchange": DEAD_LETTER_EXCHANGE,
            "x-dead-letter-routing-key": BUILD_GRAPH_ROUTING_KEY,
        },
    )
    await build_graph_queue.bind(task_exchange, BUILD_GRAPH_ROUTING_KEY)
    build_graph_dlq = await channel.declare_queue(BUILD_GRAPH_DLQ, durable=True)
    await build_graph_dlq.bind(dead_letter_exchange, BUILD_GRAPH_ROUTING_KEY)
    for attempt, delay in enumerate(RETRY_DELAYS_MS, start=1):
        routing_key = retry_routing_key(attempt)
        queue = await channel.declare_queue(
            f"{PROCESS_QUEUE}.retry.{delay}",
            durable=True,
            arguments={
                "x-message-ttl": delay,
                "x-dead-letter-exchange": TASK_EXCHANGE,
                "x-dead-letter-routing-key": PROCESS_ROUTING_KEY,
            },
        )
        await queue.bind(retry_exchange, routing_key)
        build_routing_key = graph_retry_routing_key(attempt)
        build_queue = await channel.declare_queue(
            f"{BUILD_GRAPH_QUEUE}.retry.{delay}",
            durable=True,
            arguments={
                "x-message-ttl": delay,
                "x-dead-letter-exchange": TASK_EXCHANGE,
                "x-dead-letter-routing-key": BUILD_GRAPH_ROUTING_KEY,
            },
        )
        await build_queue.bind(retry_exchange, build_routing_key)
    return PaperProcessingTopology(
        task_exchange=task_exchange,
        event_exchange=event_exchange,
        retry_exchange=retry_exchange,
        dead_letter_exchange=dead_letter_exchange,
        process_queue=process_queue,
        process_dlq=process_dlq,
        build_graph_queue=build_graph_queue,
        build_graph_dlq=build_graph_dlq,
    )


def retry_routing_key(attempt: int) -> str:
    if attempt not in range(1, len(RETRY_DELAYS_MS) + 1):
        raise ValueError("retry attempt must be between 1 and 3")
    return f"ai.retry.process-paper.{attempt}"


def graph_retry_routing_key(attempt: int) -> str:
    if attempt not in range(1, len(RETRY_DELAYS_MS) + 1):
        raise ValueError("retry attempt must be between 1 and 3")
    return f"ai.retry.build-graph.{attempt}"
