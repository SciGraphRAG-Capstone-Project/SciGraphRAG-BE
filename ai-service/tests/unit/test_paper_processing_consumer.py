import json
from pathlib import Path
from typing import Any
from uuid import UUID

import pytest

from scigraphrag.application.ports.outbound.execution_store import ClaimResult
from scigraphrag.infrastructure.rabbitmq.consumer import PaperProcessingConsumer
from scigraphrag.pipeline.source.artifact import PdfParseError

FIXTURE = Path(__file__).parents[1] / "contract" / "fixtures" / "process-paper-v1.json"


class FakeMessage:
    def __init__(
        self,
        body: bytes = FIXTURE.read_bytes(),
        attempt: int = 0,
        *,
        redelivered: bool = False,
    ) -> None:
        self.body = body
        self.headers: dict[str, object] | None = {"x-scigraphrag-attempt": attempt}
        self.redelivered = redelivered
        self.acked = False
        self.rejected = False

    async def ack(self, multiple: bool = False) -> None:
        self.acked = True

    async def reject(self, requeue: bool = False) -> None:
        self.rejected = True


class FakeStore:
    def __init__(self, claim: ClaimResult = ClaimResult.CLAIMED) -> None:
        self.claim_result = claim
        self.completed = 0
        self.failed = 0
        self.retry_attempts: list[int] = []
        self.retry_exhausted = 0

    def claim(
        self,
        command: object,
        payload_sha256: str,
        *,
        redelivered: bool = False,
        delivery_attempt: int = 0,
    ) -> ClaimResult:
        return self.claim_result

    def defer_retry(self, command: object, *, attempt: int) -> None:
        self.retry_attempts.append(attempt)

    def complete(self, command: object, outcome: object) -> None:
        self.completed += 1

    def fail_permanently(self, command: object, *, code: str, detail: str) -> None:
        self.failed += 1

    def fail_after_retries(self, command: object) -> None:
        self.retry_exhausted += 1

    def pending_events(self, limit: int) -> tuple[dict[str, object], ...]:
        return ()

    def mark_event_published(self, event_id: UUID) -> None:
        return None


class FakeUseCase:
    def __init__(self, result: object = object(), error: Exception | None = None) -> None:
        self.result = result
        self.error = error
        self.calls = 0

    def execute(self, command: object) -> Any:
        self.calls += 1
        if self.error:
            raise self.error
        return self.result


class FakeRetryPublisher:
    def __init__(self) -> None:
        self.retries: list[int] = []

    async def retry(self, body: bytes, headers: dict[str, object], attempt: int) -> None:
        self.retries.append(attempt)


@pytest.mark.unit
@pytest.mark.asyncio
async def test_commits_before_ack() -> None:
    message = FakeMessage()
    store = FakeStore()
    use_case = FakeUseCase()
    consumer = PaperProcessingConsumer(store, use_case, FakeRetryPublisher())

    await consumer.consume(message)

    assert store.completed == 1
    assert message.acked
    assert not message.rejected


@pytest.mark.unit
@pytest.mark.asyncio
async def test_redelivery_of_completed_message_is_noop() -> None:
    message = FakeMessage()
    use_case = FakeUseCase()
    consumer = PaperProcessingConsumer(
        FakeStore(ClaimResult.COMPLETED), use_case, FakeRetryPublisher()
    )

    await consumer.consume(message)

    assert use_case.calls == 0
    assert message.acked


@pytest.mark.unit
@pytest.mark.asyncio
async def test_duplicate_in_progress_message_is_acknowledged_without_execution() -> None:
    message = FakeMessage()
    use_case = FakeUseCase()
    consumer = PaperProcessingConsumer(
        FakeStore(ClaimResult.IN_PROGRESS), use_case, FakeRetryPublisher()
    )

    await consumer.consume(message)

    assert use_case.calls == 0
    assert message.acked


@pytest.mark.unit
@pytest.mark.asyncio
async def test_pending_dead_letter_is_rejected_to_queue_dlx() -> None:
    message = FakeMessage(attempt=3, redelivered=True)
    use_case = FakeUseCase()
    consumer = PaperProcessingConsumer(
        FakeStore(ClaimResult.DEAD_LETTER_PENDING), use_case, FakeRetryPublisher()
    )

    await consumer.consume(message)

    assert use_case.calls == 0
    assert message.rejected
    assert not message.acked


@pytest.mark.unit
@pytest.mark.asyncio
async def test_rejects_invalid_retry_attempt_header() -> None:
    message = FakeMessage()
    message.headers = {"x-scigraphrag-attempt": 4}
    consumer = PaperProcessingConsumer(FakeStore(), FakeUseCase(), FakeRetryPublisher())

    await consumer.consume(message)

    assert message.rejected
    assert not message.acked


@pytest.mark.unit
@pytest.mark.asyncio
async def test_malformed_message_routes_to_queue_dlx() -> None:
    message = FakeMessage(json.dumps({"schemaVersion": 1}).encode())
    consumer = PaperProcessingConsumer(FakeStore(), FakeUseCase(), FakeRetryPublisher())

    await consumer.consume(message)

    assert message.rejected
    assert not message.acked


@pytest.mark.unit
@pytest.mark.asyncio
async def test_permanent_parser_failure_emits_failure_and_acknowledges() -> None:
    message = FakeMessage()
    store = FakeStore()
    consumer = PaperProcessingConsumer(
        store, FakeUseCase(error=PdfParseError("invalid source")), FakeRetryPublisher()
    )

    await consumer.consume(message)

    assert store.failed == 1
    assert message.acked


@pytest.mark.unit
@pytest.mark.asyncio
@pytest.mark.parametrize(("attempt", "expected_retry"), [(0, 1), (1, 2), (2, 3)])
async def test_transient_failure_uses_bounded_retry(attempt: int, expected_retry: int) -> None:
    message = FakeMessage(attempt=attempt)
    publisher = FakeRetryPublisher()
    store = FakeStore()
    consumer = PaperProcessingConsumer(
        store, FakeUseCase(error=RuntimeError("temporary")), publisher
    )

    await consumer.consume(message)

    assert publisher.retries == [expected_retry]
    assert store.retry_attempts == [expected_retry]
    assert message.acked


@pytest.mark.unit
@pytest.mark.asyncio
async def test_fourth_failure_routes_to_dlq() -> None:
    message = FakeMessage(attempt=3)
    publisher = FakeRetryPublisher()
    store = FakeStore()
    consumer = PaperProcessingConsumer(
        store, FakeUseCase(error=RuntimeError("still unavailable")), publisher
    )

    await consumer.consume(message)

    assert store.retry_exhausted == 1
    assert message.rejected
    assert not message.acked
