from pathlib import Path
from typing import Any, cast

import pytest

from scigraphrag.application.dto.graph_build_message import GraphBuildOutcome
from scigraphrag.application.ports.outbound.execution_store import ClaimResult
from scigraphrag.infrastructure.rabbitmq.graph_build_consumer import GraphBuildConsumer

BODY = (Path(__file__).parents[1] / "contract" / "fixtures" / "build-graph-v1.json").read_bytes()


class FakeMessage:
    def __init__(self, *, headers: dict[str, object] | None = None) -> None:
        self.body = BODY
        self.headers = headers
        self.redelivered = False
        self.acked = 0
        self.rejected: list[bool] = []

    async def ack(self, multiple: bool = False) -> None:
        self.acked += 1

    async def reject(self, requeue: bool = False) -> None:
        self.rejected.append(requeue)


class FakeStore:
    def __init__(self) -> None:
        self.started = 0
        self.completed = 0
        self.failed: list[str] = []
        self.deferred = 0
        self.claim_result = ClaimResult.CLAIMED
        self.heartbeats = 0

    def claim(self, command: Any, payload_hash: str, owner: str) -> ClaimResult:
        assert owner
        return self.claim_result

    def mark_started(self, command: Any, owner: str) -> None:
        self.started += 1

    def complete(self, command: Any, outcome: GraphBuildOutcome, owner: str) -> None:
        self.completed += 1

    def fail(self, command: Any, code: str, owner: str) -> None:
        self.failed.append(code)

    def defer_retry(self, command: Any, owner: str) -> None:
        self.deferred += 1

    def heartbeat(self, command: Any, owner: str) -> bool:
        self.heartbeats += 1
        return True


class FakeRetry:
    def __init__(self) -> None:
        self.attempts: list[int] = []
        self.in_progress = 0

    async def retry(self, body: bytes, headers: dict[str, object], attempt: int) -> None:
        self.attempts.append(attempt)

    async def retry_in_progress(self, body: bytes, headers: dict[str, object]) -> None:
        self.in_progress += 1


class SuccessfulBuild:
    def execute(self, command: Any) -> GraphBuildOutcome:
        return GraphBuildOutcome(
            projectId=command.data.projectId,
            jobId=command.data.jobId,
            buildId=command.data.buildId,
            manifestHash=command.data.manifestHash,
            artifactGatePassed=True,
            scientificGatePassed=True,
            integrityGatePassed=True,
            retrievalReadinessGatePassed=True,
            qualitySummary={},
        )


class FailingBuild:
    def __init__(self, error: Exception) -> None:
        self.error = error

    def execute(self, command: Any) -> GraphBuildOutcome:
        raise self.error


@pytest.mark.unit
@pytest.mark.asyncio
async def test_completes_durably_before_ack() -> None:
    store, retry, message = FakeStore(), FakeRetry(), FakeMessage()
    consumer = GraphBuildConsumer(cast(Any, store), SuccessfulBuild(), cast(Any, retry))

    await consumer.consume(cast(Any, message))

    assert store.completed == 1
    assert store.started == 1
    assert message.acked == 1
    assert message.rejected == []


@pytest.mark.unit
@pytest.mark.asyncio
async def test_permanent_invalid_build_emits_failure_without_retry() -> None:
    store, retry, message = FakeStore(), FakeRetry(), FakeMessage()
    consumer = GraphBuildConsumer(
        cast(Any, store), FailingBuild(ValueError("invalid")), cast(Any, retry)
    )

    await consumer.consume(cast(Any, message))

    assert store.failed == ["ValueError"]
    assert retry.attempts == []
    assert message.acked == 1


@pytest.mark.unit
@pytest.mark.asyncio
async def test_transient_failure_uses_next_bounded_retry() -> None:
    store, retry, message = FakeStore(), FakeRetry(), FakeMessage(headers={})
    consumer = GraphBuildConsumer(
        cast(Any, store), FailingBuild(RuntimeError("transient")), cast(Any, retry)
    )

    await consumer.consume(cast(Any, message))

    assert store.deferred == 1
    assert retry.attempts == [1]
    assert message.acked == 1


@pytest.mark.unit
@pytest.mark.asyncio
async def test_retry_exhaustion_emits_terminal_failure_then_dead_letters() -> None:
    store, retry, message = (
        FakeStore(),
        FakeRetry(),
        FakeMessage(headers={"x-scigraphrag-attempt": 3}),
    )
    consumer = GraphBuildConsumer(
        cast(Any, store), FailingBuild(RuntimeError("transient")), cast(Any, retry)
    )

    await consumer.consume(cast(Any, message))

    assert store.failed == ["RETRY_EXHAUSTED"]
    assert retry.attempts == []
    assert message.rejected == [False]


@pytest.mark.unit
@pytest.mark.asyncio
async def test_in_progress_build_is_requeued_without_consuming_failure_retry() -> None:
    store, retry, message = FakeStore(), FakeRetry(), FakeMessage(headers={})
    store.claim_result = ClaimResult.IN_PROGRESS
    consumer = GraphBuildConsumer(cast(Any, store), SuccessfulBuild(), cast(Any, retry))

    await consumer.consume(cast(Any, message))

    assert retry.in_progress == 1
    assert retry.attempts == []
    assert store.started == 0
    assert message.acked == 1
