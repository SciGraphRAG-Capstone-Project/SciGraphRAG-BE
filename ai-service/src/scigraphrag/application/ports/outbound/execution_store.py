"""Durable Inbox/execution/Outbox port owned by the AI runtime."""

from enum import StrEnum
from typing import Protocol
from uuid import UUID

from scigraphrag.application.dto.processing_message import ProcessingCommand, ProcessingOutcome


class ClaimResult(StrEnum):
    CLAIMED = "CLAIMED"
    COMPLETED = "COMPLETED"
    IN_PROGRESS = "IN_PROGRESS"
    DEAD_LETTER_PENDING = "DEAD_LETTER_PENDING"


class PayloadHashConflictError(RuntimeError):
    """The same message identity was reused with different content."""


class ExecutionStore(Protocol):
    def claim(
        self,
        command: ProcessingCommand,
        payload_sha256: str,
        *,
        redelivered: bool = False,
        delivery_attempt: int = 0,
    ) -> ClaimResult: ...

    def defer_retry(self, command: ProcessingCommand, *, attempt: int) -> None: ...

    def complete(self, command: ProcessingCommand, outcome: ProcessingOutcome) -> None: ...

    def fail_permanently(self, command: ProcessingCommand, *, code: str, detail: str) -> None: ...

    def fail_after_retries(self, command: ProcessingCommand) -> None: ...

    def pending_events(self, limit: int) -> tuple[dict[str, object], ...]: ...

    def mark_event_published(self, event_id: UUID) -> None: ...
