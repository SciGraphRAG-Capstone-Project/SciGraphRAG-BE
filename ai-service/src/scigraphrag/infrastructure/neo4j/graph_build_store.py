"""Durable graph-build Inbox/Outbox state in the AI-owned Neo4j store."""

import json
from datetime import UTC, datetime
from hashlib import sha256
from typing import Literal
from uuid import NAMESPACE_URL, uuid5

from neo4j import Driver, GraphDatabase

from scigraphrag.application.dto.graph_build_message import (
    GraphBuildCommand,
    GraphBuildFailure,
    GraphBuildOutcome,
    GraphBuildResultEvent,
)
from scigraphrag.application.ports.outbound.execution_store import ClaimResult

LEASE_SECONDS = 300


class GraphBuildPayloadConflictError(RuntimeError):
    """A message identity was reused with different canonical bytes."""


class Neo4jGraphBuildStore:
    def __init__(self, driver: Driver, database: str = "neo4j") -> None:
        self._driver = driver
        self._database = database

    @classmethod
    def connect(
        cls, uri: str, username: str, password: str, database: str
    ) -> "Neo4jGraphBuildStore":
        return cls(GraphDatabase.driver(uri, auth=(username, password)), database)

    def close(self) -> None:
        self._driver.close()

    def claim(self, command: GraphBuildCommand, payload_hash: str, owner: str) -> ClaimResult:
        with self._driver.session(database=self._database) as session:
            record = session.run(
                """
                MERGE (inbox:IntegrationInbox {messageId: $messageId})
                ON CREATE SET inbox.payloadHash = $payloadHash,
                    inbox.messageType = $messageType, inbox.status = 'CLAIMED',
                    inbox.receivedAt = datetime()
                MERGE (task:GraphBuildExecution {buildId: $buildId})
                ON CREATE SET task.projectId = $projectId, task.jobId = $jobId,
                    task.commandHash = $payloadHash, task.status = 'NEW',
                    task.startedAt = datetime()
                MERGE (inbox)-[:EXECUTES]->(task)
                WITH inbox, task, task.status AS priorStatus,
                     coalesce(task.leaseUntil < datetime(), true) AS expired
                FOREACH (_ IN CASE WHEN inbox.payloadHash = $payloadHash
                                      AND task.commandHash = $payloadHash
                                      AND (priorStatus IN ['NEW', 'RETRYING']
                                           OR (priorStatus = 'RUNNING' AND expired))
                                   THEN [1] ELSE [] END |
                    SET task.status = 'RUNNING', task.attemptCount =
                        coalesce(task.attemptCount, 0) + 1, inbox.status = 'CLAIMED',
                        task.owner = $owner, task.heartbeatAt = datetime(),
                        task.leaseUntil = datetime() + duration({seconds: $leaseSeconds}))
                RETURN inbox.payloadHash AS payloadHash, task.commandHash AS commandHash,
                       priorStatus, expired
                """,
                messageId=str(command.messageId),
                payloadHash=payload_hash,
                messageType=command.messageType,
                buildId=str(command.data.buildId),
                projectId=str(command.data.projectId),
                jobId=str(command.data.jobId),
                owner=owner,
                leaseSeconds=LEASE_SECONDS,
            ).single(strict=True)
        if record["payloadHash"] != payload_hash or record["commandHash"] != payload_hash:
            raise GraphBuildPayloadConflictError(
                "graph build identity conflicts with prior payload"
            )
        if record["priorStatus"] in {"NEW", "RETRYING"} or (
            record["priorStatus"] == "RUNNING" and record["expired"]
        ):
            return ClaimResult.CLAIMED
        if record["priorStatus"] == "RUNNING":
            return ClaimResult.IN_PROGRESS
        return ClaimResult.COMPLETED

    def heartbeat(self, command: GraphBuildCommand, owner: str) -> bool:
        with self._driver.session(database=self._database) as session:
            record = session.run(
                "MATCH (task:GraphBuildExecution "
                "{buildId: $buildId, status: 'RUNNING', owner: $owner}) "
                "SET task.heartbeatAt = datetime(), "
                "task.leaseUntil = datetime() + duration({seconds: $leaseSeconds}) "
                "RETURN task.buildId AS buildId",
                buildId=str(command.data.buildId),
                owner=owner,
                leaseSeconds=LEASE_SECONDS,
            ).single()
        return record is not None

    def complete(self, command: GraphBuildCommand, outcome: GraphBuildOutcome, owner: str) -> None:
        self._finish(command, "GRAPH_BUILT", outcome, "COMPLETED", owner)

    def mark_started(self, command: GraphBuildCommand, owner: str) -> None:
        event_id = uuid5(NAMESPACE_URL, f"{command.messageId}:GRAPH_BUILD_STARTED")
        event = {
            "messageId": str(event_id),
            "messageType": "GRAPH_BUILD_STARTED",
            "schemaVersion": 1,
            "occurredAt": datetime.now(UTC).isoformat(),
            "producer": "ai-worker",
            "correlationId": str(command.correlationId),
            "causationId": str(command.messageId),
            "aggregateId": str(command.data.buildId),
            "idempotencyKey": f"{command.data.buildId}:graph_build_started",
            "data": {
                "projectId": str(command.data.projectId),
                "jobId": str(command.data.jobId),
                "buildId": str(command.data.buildId),
                "manifestHash": command.data.manifestHash,
            },
        }
        payload = json.dumps(event, ensure_ascii=False, separators=(",", ":"), sort_keys=True)
        with self._driver.session(database=self._database) as session:
            session.run(
                """
                MATCH (inbox:IntegrationInbox {messageId: $messageId})-[:EXECUTES]->
                      (task:GraphBuildExecution {
                          buildId: $buildId, status: 'RUNNING', owner: $owner})
                MERGE (outbox:IntegrationOutbox {eventId: $eventId})
                ON CREATE SET outbox.messageType = 'GRAPH_BUILD_STARTED',
                    outbox.payloadJson = $payload, outbox.payloadHash = $payloadHash,
                    outbox.status = 'PENDING', outbox.createdAt = datetime()
                MERGE (task)-[:EMITTED]->(outbox)
                """,
                messageId=str(command.messageId),
                buildId=str(command.data.buildId),
                owner=owner,
                eventId=str(event_id),
                payload=payload,
                payloadHash=sha256(payload.encode()).hexdigest(),
            ).consume()

    def fail(self, command: GraphBuildCommand, code: str, owner: str) -> None:
        self._finish(
            command,
            "OPERATION_FAILED",
            GraphBuildFailure(
                projectId=command.data.projectId,
                jobId=command.data.jobId,
                buildId=command.data.buildId,
                manifestHash=command.data.manifestHash,
                failureCode=code[:120],
            ),
            "FAILED",
            owner,
        )

    def defer_retry(self, command: GraphBuildCommand, owner: str) -> None:
        with self._driver.session(database=self._database) as session:
            session.run(
                "MATCH (task:GraphBuildExecution {buildId: $buildId, "
                "status: 'RUNNING', owner: $owner}) "
                "SET task.status = 'RETRYING', task.retryScheduledAt = datetime()",
                buildId=str(command.data.buildId),
                owner=owner,
            ).consume()

    def _finish(
        self,
        command: GraphBuildCommand,
        message_type: Literal["GRAPH_BUILT", "OPERATION_FAILED"],
        data: GraphBuildOutcome | GraphBuildFailure,
        status: str,
        owner: str,
    ) -> None:
        event_id = uuid5(NAMESPACE_URL, f"{command.messageId}:{message_type}")
        event = GraphBuildResultEvent(
            messageId=event_id,
            messageType=message_type,
            schemaVersion=1,
            occurredAt=datetime.now(UTC),
            producer="ai-worker",
            correlationId=command.correlationId,
            causationId=command.messageId,
            aggregateId=command.data.buildId,
            idempotencyKey=f"{command.data.buildId}:{message_type.lower()}",
            data=data,
        ).model_dump(mode="json")
        payload = json.dumps(event, ensure_ascii=False, separators=(",", ":"), sort_keys=True)
        with self._driver.session(database=self._database) as session:
            session.run(
                """
                MATCH (inbox:IntegrationInbox {messageId: $messageId})-[:EXECUTES]->
                      (task:GraphBuildExecution {
                          buildId: $buildId, status: 'RUNNING', owner: $owner})
                SET inbox.status = $status, inbox.processedAt = datetime(),
                    task.status = $status, task.finishedAt = datetime()
                MERGE (outbox:IntegrationOutbox {eventId: $eventId})
                ON CREATE SET outbox.messageType = $messageType,
                    outbox.payloadJson = $payload, outbox.payloadHash = $payloadHash,
                    outbox.status = 'PENDING', outbox.createdAt = datetime()
                MERGE (task)-[:EMITTED]->(outbox)
                """,
                messageId=str(command.messageId),
                buildId=str(command.data.buildId),
                owner=owner,
                status=status,
                eventId=str(event_id),
                messageType=message_type,
                payload=payload,
                payloadHash=sha256(payload.encode()).hexdigest(),
            ).consume()
