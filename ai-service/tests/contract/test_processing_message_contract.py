import json
from pathlib import Path

import pytest
from pydantic import ValidationError

from scigraphrag.application.dto.processing_message import (
    MessageType,
    ProcessingFailure,
    ProcessingOutcome,
    ProcessingResultEvent,
    ResultMessageType,
)
from scigraphrag.infrastructure.rabbitmq.consumer import decode_command

FIXTURE = Path(__file__).parent / "fixtures" / "process-paper-v1.json"
REPROCESS_FIXTURE = Path(__file__).parent / "fixtures" / "reprocess-paper-v1.json"
PROCESSED_FIXTURE = Path(__file__).parent / "fixtures" / "paper-processed-v1.json"
FAILED_FIXTURE = Path(__file__).parent / "fixtures" / "paper-processing-failed-v1.json"


@pytest.mark.contract
def test_decodes_neutral_process_paper_fixture() -> None:
    command, payload_hash = decode_command(FIXTURE.read_bytes())

    assert command.messageType is MessageType.PROCESS_PAPER
    assert command.aggregateId == command.data.processingRunId
    assert len(payload_hash) == 64


@pytest.mark.contract
def test_decodes_neutral_reprocess_paper_fixture() -> None:
    command, payload_hash = decode_command(REPROCESS_FIXTURE.read_bytes())

    assert command.messageType is MessageType.REPROCESS_PAPER
    assert command.aggregateId == command.data.processingRunId
    assert command.data.previousProcessingRunId is not None
    assert len(payload_hash) == 64


@pytest.mark.contract
@pytest.mark.parametrize(
    ("field", "value"),
    [("schemaVersion", 2), ("producer", "unknown-service")],
)
def test_rejects_incompatible_envelope(field: str, value: object) -> None:
    payload = json.loads(FIXTURE.read_text(encoding="utf-8"))
    payload[field] = value

    with pytest.raises(ValidationError):
        decode_command(json.dumps(payload).encode())


@pytest.mark.contract
def test_rejects_forbidden_secret_field() -> None:
    payload = json.loads(FIXTURE.read_text(encoding="utf-8"))
    payload["data"]["refreshToken"] = "must-not-cross-broker"

    with pytest.raises(ValueError, match="forbidden"):
        decode_command(json.dumps(payload).encode())


@pytest.mark.contract
@pytest.mark.parametrize(
    "key",
    [
        "projects/other/papers/x/sources/y/source.pdf",
        "projects/20000000-0000-0000-0000-000000000003/papers/"
        "20000000-0000-0000-0000-000000000005/sources/"
        "20000000-0000-0000-0000-000000000006/../source.pdf",
    ],
)
def test_rejects_source_object_outside_exact_lineage(key: str) -> None:
    payload = json.loads(FIXTURE.read_text(encoding="utf-8"))
    payload["data"]["sourceObject"]["key"] = key

    with pytest.raises(ValidationError, match=r"sourceObject\.key"):
        decode_command(json.dumps(payload).encode())


@pytest.mark.contract
def test_decodes_neutral_paper_processed_fixture() -> None:
    event = ProcessingResultEvent.model_validate_json(PROCESSED_FIXTURE.read_bytes())

    assert event.messageType is ResultMessageType.PAPER_PROCESSED
    assert isinstance(event.data, ProcessingOutcome)
    assert event.aggregateId == event.data.processingRunId
    assert event.data.parseArtifact.key.endswith("/parse-artifact.json")
    assert event.data.chunkArtifact.key.endswith("/chunk-artifact.json")


@pytest.mark.contract
def test_decodes_neutral_paper_processing_failed_fixture() -> None:
    event = ProcessingResultEvent.model_validate_json(FAILED_FIXTURE.read_bytes())

    assert event.messageType is ResultMessageType.OPERATION_FAILED
    assert isinstance(event.data, ProcessingFailure)
    assert event.aggregateId == event.data.processingRunId
    assert not event.data.retryable


@pytest.mark.contract
def test_rejects_result_type_that_does_not_match_payload() -> None:
    payload = json.loads(PROCESSED_FIXTURE.read_text(encoding="utf-8"))
    payload["messageType"] = "OPERATION_FAILED"

    with pytest.raises(ValidationError, match="messageType does not match"):
        ProcessingResultEvent.model_validate(payload)
