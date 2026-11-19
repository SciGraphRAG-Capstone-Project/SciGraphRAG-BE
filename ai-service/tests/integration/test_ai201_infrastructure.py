import asyncio
import os
import time
from hashlib import sha256
from pathlib import Path
from uuid import UUID, uuid4

import aio_pika
import boto3  # type: ignore[import-untyped]
import pytest
from aio_pika.exceptions import QueueEmpty

from scigraphrag.application.dto.processing_message import ObjectReference, ProcessingOutcome
from scigraphrag.application.ports.outbound.artifact_store import ArtifactIntegrityError
from scigraphrag.application.ports.outbound.execution_store import (
    ClaimResult,
    PayloadHashConflictError,
)
from scigraphrag.infrastructure.neo4j.execution_store import Neo4jExecutionStore
from scigraphrag.infrastructure.object_storage.s3_artifact_store import S3ArtifactStore
from scigraphrag.infrastructure.rabbitmq.consumer import decode_command
from scigraphrag.infrastructure.rabbitmq.publisher import RabbitRetryPublisher
from scigraphrag.infrastructure.rabbitmq.topology import declare_topology

FIXTURE = Path(__file__).parents[1] / "contract" / "fixtures" / "process-paper-v1.json"
pytestmark = pytest.mark.integration


async def _wait_for_message(queue: object, wait_seconds: float) -> aio_pika.IncomingMessage:
    deadline = time.monotonic() + wait_seconds
    while time.monotonic() < deadline:
        try:
            return await queue.get(timeout=2)  # type: ignore[attr-defined,no-any-return]
        except QueueEmpty:
            await asyncio.sleep(0.25)
    raise AssertionError("timed out waiting for RabbitMQ message")


def _required(name: str) -> str:
    if os.environ.get("AI201_INTEGRATION") != "1":
        pytest.skip("set AI201_INTEGRATION=1 to run required disposable-infrastructure tests")
    value = os.environ.get(name)
    if not value:
        pytest.fail(f"missing required integration setting {name}")
    return value


def test_s3_checksum_round_trip_and_mismatch(tmp_path: Path) -> None:
    endpoint = _required("AI_S3_ENDPOINT_URL")
    bucket = _required("AI_S3_BUCKET")
    client = boto3.client(
        "s3",
        endpoint_url=endpoint,
        region_name=os.environ.get("AWS_REGION", "us-east-1"),
        aws_access_key_id=_required("AWS_ACCESS_KEY_ID"),
        aws_secret_access_key=_required("AWS_SECRET_ACCESS_KEY"),
    )
    try:
        client.create_bucket(Bucket=bucket)
    except client.exceptions.BucketAlreadyOwnedByYou:
        pass
    body = b"%PDF-1.7 integration"
    key = "ai201/source.pdf"
    client.put_object(Bucket=bucket, Key=key, Body=body, ContentType="application/pdf")
    store = S3ArtifactStore(bucket=bucket, endpoint_url=endpoint, region_name="us-east-1")
    reference = {
        "key": key,
        "sha256": sha256(body).hexdigest(),
        "contentType": "application/pdf",
        "sizeBytes": len(body),
    }
    store.download_verified(ObjectReference.model_validate(reference), tmp_path / "source.pdf")
    reference["sha256"] = "0" * 64
    with pytest.raises(ArtifactIntegrityError):
        store.download_verified(ObjectReference.model_validate(reference), tmp_path / "bad.pdf")


def test_neo4j_inbox_redelivery_hash_conflict_and_outbox() -> None:
    store = Neo4jExecutionStore.connect(
        _required("AI_NEO4J_URI"),
        _required("AI_NEO4J_USERNAME"),
        _required("AI_NEO4J_PASSWORD"),
        os.environ.get("AI_NEO4J_DATABASE", "neo4j"),
    )
    command, payload_hash = decode_command(FIXTURE.read_bytes())
    run_id = uuid4()
    command = command.model_copy(
        update={
            "messageId": uuid4(),
            "aggregateId": run_id,
            "data": command.data.model_copy(update={"processingRunId": run_id}),
        }
    )
    try:
        store.ensure_schema()
        assert store.claim(command, payload_hash) is ClaimResult.CLAIMED
        with pytest.raises(PayloadHashConflictError):
            store.claim(command, "0" * 64)
        object_ref = command.data.sourceObject.model_copy(
            update={"contentType": "application/json"}
        )
        outcome = ProcessingOutcome(
            projectId=command.data.projectId,
            jobId=command.data.jobId,
            paperId=command.data.paperId,
            sourceId=command.data.sourceId,
            processingRunId=command.data.processingRunId,
            parseArtifact=object_ref,
            chunkArtifact=object_ref,
            sourceSha256="a" * 64,
            parseArtifactSha256="b" * 64,
            chunkArtifactSha256="c" * 64,
            conversionStatus="success",
            issueCodes=(),
        )
        store.complete(command, outcome)
        assert store.claim(command, payload_hash) is ClaimResult.COMPLETED
        events = store.pending_events(10)
        assert len(events) == 1
        event_id = events[0]["eventId"]
        assert isinstance(event_id, UUID)
        store.mark_event_published(event_id)
        assert store.pending_events(10) == ()
    finally:
        store.close()


@pytest.mark.asyncio
async def test_rabbit_retry_redelivery_and_dead_letter() -> None:
    connection = await aio_pika.connect_robust(_required("AI_RABBITMQ_URL"))
    async with connection:
        channel = await connection.channel(publisher_confirms=True)
        topology = await declare_topology(channel)
        await topology.process_queue.purge()
        await topology.process_dlq.purge()
        publisher = RabbitRetryPublisher(topology.retry_exchange, topology.dead_letter_exchange)
        await publisher.retry(FIXTURE.read_bytes(), {}, 1)
        redelivered = await _wait_for_message(topology.process_queue, 15)
        assert redelivered.headers["x-scigraphrag-attempt"] == 1
        await redelivered.reject(requeue=False)
        dead_letter = await _wait_for_message(topology.process_dlq, 5)
        assert dead_letter.body == FIXTURE.read_bytes()
        await dead_letter.ack()
