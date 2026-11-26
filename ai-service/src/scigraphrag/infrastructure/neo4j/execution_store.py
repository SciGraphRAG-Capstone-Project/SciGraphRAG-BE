"""Neo4j Inbox, TaskExecution and IntegrationOutbox implementation."""

import json
from datetime import UTC, datetime
from hashlib import sha256
from uuid import NAMESPACE_URL, UUID, uuid5

from neo4j import Driver, GraphDatabase, ManagedTransaction

from scigraphrag.application.dto.processing_message import (
    ProcessingCommand,
    ProcessingFailure,
    ProcessingOutcome,
    ProcessingResultEvent,
    ResultMessageType,
)
from scigraphrag.application.ports.outbound.execution_store import (
    ClaimResult,
    PayloadHashConflictError,
)


class Neo4jExecutionStore:
    def __init__(self, driver: Driver, database: str = "neo4j") -> None:
        self._driver = driver
        self._database = database

    @classmethod
    def connect(
        cls, uri: str, username: str, password: str, database: str
    ) -> "Neo4jExecutionStore":
        return cls(GraphDatabase.driver(uri, auth=(username, password)), database)

    def close(self) -> None:
        self._driver.close()

    def ensure_schema(self) -> None:
        statements = (
            "CREATE CONSTRAINT integration_inbox_message IF NOT EXISTS "
            "FOR (n:IntegrationInbox) REQUIRE n.messageId IS UNIQUE",
            "CREATE CONSTRAINT task_execution_run IF NOT EXISTS "
            "FOR (n:TaskExecution) REQUIRE n.processingRunId IS UNIQUE",
            "CREATE CONSTRAINT integration_outbox_event IF NOT EXISTS "
            "FOR (n:IntegrationOutbox) REQUIRE n.eventId IS UNIQUE",
            "CREATE INDEX integration_outbox_pending IF NOT EXISTS "
            "FOR (n:IntegrationOutbox) ON (n.status, n.createdAt)",
        )
        with self._driver.session(database=self._database) as session:
            for statement in statements:
                session.run(statement).consume()

    def claim(
        self,
        command: ProcessingCommand,
        payload_sha256: str,
        *,
        redelivered: bool = False,
        delivery_attempt: int = 0,
    ) -> ClaimResult:
        with self._driver.session(database=self._database) as session:
            record = session.execute_write(
                self._claim,
                command,
                payload_sha256,
                redelivered,
                delivery_attempt,
            )
        prior_status = record["priorStatus"]
        if (
            prior_status == "NEW"
            or (prior_status == "RETRYING" and record["retryAttempt"] == delivery_attempt)
            or (prior_status == "RUNNING" and redelivered)
        ):
            return ClaimResult.CLAIMED
        if prior_status in {"RUNNING", "RETRYING"}:
            return ClaimResult.IN_PROGRESS
        if prior_status == "DLQ_PENDING":
            return ClaimResult.DEAD_LETTER_PENDING
        if prior_status in {"COMPLETED", "FAILED"}:
            return ClaimResult.COMPLETED
        raise RuntimeError(f"Unsupported task execution status: {prior_status}")

    @staticmethod
    def _claim(
        tx: ManagedTransaction,
        command: ProcessingCommand,
        payload_sha256: str,
        redelivered: bool,
        delivery_attempt: int,
    ) -> dict[str, object]:
        record = tx.run(
            """
            MERGE (i:IntegrationInbox {messageId: $messageId})
            ON CREATE SET i.payloadHash = $payloadHash, i.messageType = $messageType,
                          i.status = 'CLAIMED', i.receivedAt = datetime()
            MERGE (t:TaskExecution {processingRunId: $processingRunId})
            ON CREATE SET t.projectId = $projectId, t.jobId = $jobId,
                          t.correlationId = $correlationId, t.status = 'NEW',
                          t.commandHash = $payloadHash,
                          t.startedAt = datetime()
            MERGE (i)-[:EXECUTES]->(t)
            WITH i, t, t.status AS priorStatus
            FOREACH (_ IN CASE
                WHEN priorStatus = 'NEW'
                     OR (priorStatus = 'RETRYING'
                         AND coalesce(t.retryAttempt, -1) = $deliveryAttempt)
                     OR ($redelivered AND priorStatus = 'RUNNING')
                THEN [1] ELSE [] END |
                SET t.status = 'RUNNING', t.claimedAt = datetime(),
                    t.attemptCount = coalesce(t.attemptCount, 0) + 1,
                    i.status = 'CLAIMED'
            )
            RETURN i.payloadHash AS payloadHash, t.commandHash AS commandHash,
                   priorStatus AS priorStatus, coalesce(t.retryAttempt, -1) AS retryAttempt
            """,
            messageId=str(command.messageId),
            payloadHash=payload_sha256,
            messageType=command.messageType.value,
            processingRunId=str(command.data.processingRunId),
            projectId=str(command.data.projectId),
            jobId=str(command.data.jobId),
            correlationId=str(command.correlationId),
            redelivered=redelivered,
            deliveryAttempt=delivery_attempt,
        ).single(strict=True)
        result: dict[str, object] = {
            "payloadHash": record["payloadHash"],
            "commandHash": record["commandHash"],
            "priorStatus": record["priorStatus"],
            "retryAttempt": record["retryAttempt"],
        }
        if result["payloadHash"] != payload_sha256 or result["commandHash"] != payload_sha256:
            raise PayloadHashConflictError(
                "messageId or processingRunId was reused with a different payload hash"
            )
        return result

    def defer_retry(self, command: ProcessingCommand, *, attempt: int) -> None:
        with self._driver.session(database=self._database) as session:
            changed = session.run(
                """
                MATCH (i:IntegrationInbox {messageId: $messageId})-[:EXECUTES]->
                      (t:TaskExecution {processingRunId: $processingRunId, status: 'RUNNING'})
                SET i.status = 'RETRYING', t.status = 'RETRYING',
                    t.retryAttempt = $attempt, t.retryScheduledAt = datetime()
                RETURN count(t) AS changed
                """,
                messageId=str(command.messageId),
                processingRunId=str(command.data.processingRunId),
                attempt=attempt,
            ).single(strict=True)["changed"]
        if changed != 1:
            raise RuntimeError("running task execution could not be deferred for retry")

    def complete(self, command: ProcessingCommand, outcome: ProcessingOutcome) -> None:
        event_id = uuid5(NAMESPACE_URL, f"{command.messageId}:PAPER_PROCESSED")
        event = self._event(command, event_id, ResultMessageType.PAPER_PROCESSED, outcome)
        with self._driver.session(database=self._database) as session:
            session.execute_write(self._finish, command, event_id, event, "COMPLETED", None)

    def fail_permanently(self, command: ProcessingCommand, *, code: str, detail: str) -> None:
        event_id = uuid5(NAMESPACE_URL, f"{command.messageId}:OPERATION_FAILED")
        event = self._failure_event(command, event_id, code=code, detail=detail)
        with self._driver.session(database=self._database) as session:
            session.execute_write(self._finish, command, event_id, event, "FAILED", code)

    def fail_after_retries(self, command: ProcessingCommand) -> None:
        event_id = uuid5(NAMESPACE_URL, f"{command.messageId}:OPERATION_FAILED")
        code = "RETRY_EXHAUSTED"
        event = self._failure_event(
            command,
            event_id,
            code=code,
            detail="Paper processing exhausted the approved retry schedule",
        )
        with self._driver.session(database=self._database) as session:
            session.execute_write(self._finish, command, event_id, event, "DLQ_PENDING", code)

    @staticmethod
    def _finish(
        tx: ManagedTransaction,
        command: ProcessingCommand,
        event_id: UUID,
        event: dict[str, object],
        status: str,
        failure_code: str | None,
    ) -> None:
        payload = json.dumps(event, ensure_ascii=False, separators=(",", ":"), sort_keys=True)
        tx.run(
            """
            MATCH (i:IntegrationInbox {messageId: $messageId})-[:EXECUTES]->
                  (t:TaskExecution {processingRunId: $processingRunId})
            SET i.status = $status, i.processedAt = datetime(),
                t.status = $status, t.finishedAt = datetime(), t.failureCode = $failureCode,
                t.resultJson = $payloadJson, t.resultHash = $payloadHash
            MERGE (o:IntegrationOutbox {eventId: $eventId})
            ON CREATE SET o.messageType = $messageType, o.payloadJson = $payloadJson,
                          o.payloadHash = $payloadHash, o.status = 'PENDING',
                          o.createdAt = datetime()
            MERGE (t)-[:EMITTED]->(o)
            """,
            messageId=str(command.messageId),
            processingRunId=str(command.data.processingRunId),
            status=status,
            failureCode=failure_code,
            eventId=str(event_id),
            messageType=event["messageType"],
            payloadJson=payload,
            payloadHash=sha256(payload.encode("utf-8")).hexdigest(),
        ).consume()

    def pending_events(self, limit: int) -> tuple[dict[str, object], ...]:
        with self._driver.session(database=self._database) as session:
            records = session.run(
                """
                MATCH (o:IntegrationOutbox {status: 'PENDING'})
                RETURN o.eventId AS eventId, o['messageType'] AS messageType,
                       o['payloadJson'] AS payloadJson
                ORDER BY o.createdAt LIMIT $limit
                """,
                limit=limit,
            )
            return tuple(
                {
                    "eventId": UUID(record["eventId"]),
                    "messageType": record["messageType"],
                    "payload": json.loads(record["payloadJson"]),
                }
                for record in records
            )

    def mark_event_published(self, event_id: UUID) -> None:
        with self._driver.session(database=self._database) as session:
            session.run(
                "MATCH (o:IntegrationOutbox {eventId: $eventId}) "
                "SET o.status = 'PUBLISHED', o.publishedAt = datetime()",
                eventId=str(event_id),
            ).consume()

    @staticmethod
    def _event(
        command: ProcessingCommand,
        event_id: UUID,
        message_type: ResultMessageType,
        data: ProcessingOutcome | ProcessingFailure,
    ) -> dict[str, object]:
        return ProcessingResultEvent(
            messageId=event_id,
            messageType=message_type,
            schemaVersion=1,
            occurredAt=datetime.now(UTC),
            producer="ai-worker",
            correlationId=command.correlationId,
            causationId=command.messageId,
            aggregateId=command.aggregateId,
            idempotencyKey=f"{command.idempotencyKey}:{message_type.value}",
            data=data,
        ).model_dump(mode="json")

    @classmethod
    def _failure_event(
        cls,
        command: ProcessingCommand,
        event_id: UUID,
        *,
        code: str,
        detail: str,
    ) -> dict[str, object]:
        return cls._event(
            command,
            event_id,
            ResultMessageType.OPERATION_FAILED,
            ProcessingFailure(
                projectId=command.data.projectId,
                jobId=command.data.jobId,
                paperId=command.data.paperId,
                sourceId=command.data.sourceId,
                processingRunId=command.data.processingRunId,
                code=code,
                detail=detail,
                retryable=False,
            ),
        )
