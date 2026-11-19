"""Neo4j Inbox, TaskExecution and IntegrationOutbox implementation."""

import json
from datetime import UTC, datetime
from hashlib import sha256
from typing import Any
from uuid import NAMESPACE_URL, UUID, uuid5

from neo4j import Driver, GraphDatabase, ManagedTransaction

from scigraphrag.application.dto.processing_message import ProcessingCommand, ProcessingOutcome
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

    def claim(self, command: ProcessingCommand, payload_sha256: str) -> ClaimResult:
        with self._driver.session(database=self._database) as session:
            record = session.execute_write(self._claim, command, payload_sha256)
        if record["payloadHash"] != payload_sha256 or record["commandHash"] != payload_sha256:
            raise PayloadHashConflictError(
                "messageId or processingRunId was reused with a different payload hash"
            )
        return ClaimResult.COMPLETED if record["status"] == "COMPLETED" else ClaimResult.CLAIMED

    @staticmethod
    def _claim(
        tx: ManagedTransaction, command: ProcessingCommand, payload_sha256: str
    ) -> dict[str, str]:
        record = tx.run(
            """
            MERGE (i:IntegrationInbox {messageId: $messageId})
            ON CREATE SET i.payloadHash = $payloadHash, i.messageType = $messageType,
                          i.status = 'CLAIMED', i.receivedAt = datetime()
            MERGE (t:TaskExecution {processingRunId: $processingRunId})
            ON CREATE SET t.projectId = $projectId, t.jobId = $jobId,
                          t.correlationId = $correlationId, t.status = 'RUNNING',
                          t.commandHash = $payloadHash,
                          t.startedAt = datetime()
            MERGE (i)-[:EXECUTES]->(t)
            RETURN i.payloadHash AS payloadHash, t.commandHash AS commandHash,
                   t.status AS status
            """,
            messageId=str(command.messageId),
            payloadHash=payload_sha256,
            messageType=command.messageType.value,
            processingRunId=str(command.data.processingRunId),
            projectId=str(command.data.projectId),
            jobId=str(command.data.jobId),
            correlationId=str(command.correlationId),
        ).single(strict=True)
        return {
            "payloadHash": record["payloadHash"],
            "commandHash": record["commandHash"],
            "status": record["status"],
        }

    def complete(self, command: ProcessingCommand, outcome: ProcessingOutcome) -> None:
        event_id = uuid5(NAMESPACE_URL, f"{command.messageId}:PAPER_PROCESSED")
        event = self._event(command, event_id, "PAPER_PROCESSED", outcome.model_dump(mode="json"))
        with self._driver.session(database=self._database) as session:
            session.execute_write(self._finish, command, event_id, event, "COMPLETED", None)

    def fail_permanently(self, command: ProcessingCommand, *, code: str, detail: str) -> None:
        event_id = uuid5(NAMESPACE_URL, f"{command.messageId}:OPERATION_FAILED")
        data = {
            "projectId": str(command.data.projectId),
            "jobId": str(command.data.jobId),
            "paperId": str(command.data.paperId),
            "processingRunId": str(command.data.processingRunId),
            "code": code,
            "detail": detail,
            "retryable": False,
        }
        event = self._event(command, event_id, "OPERATION_FAILED", data)
        with self._driver.session(database=self._database) as session:
            session.execute_write(self._finish, command, event_id, event, "FAILED", code)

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
        message_type: str,
        data: dict[str, Any],
    ) -> dict[str, object]:
        return {
            "messageId": str(event_id),
            "messageType": message_type,
            "schemaVersion": 1,
            "occurredAt": datetime.now(UTC).isoformat().replace("+00:00", "Z"),
            "producer": "ai-worker",
            "correlationId": str(command.correlationId),
            "causationId": str(command.messageId),
            "aggregateId": str(command.aggregateId),
            "idempotencyKey": f"{command.idempotencyKey}:{message_type}",
            "data": data,
        }
