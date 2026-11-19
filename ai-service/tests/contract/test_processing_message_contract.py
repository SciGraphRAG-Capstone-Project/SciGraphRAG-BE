import json
from pathlib import Path

import pytest
from pydantic import ValidationError

from scigraphrag.application.dto.processing_message import MessageType
from scigraphrag.infrastructure.rabbitmq.consumer import decode_command

FIXTURE = Path(__file__).parent / "fixtures" / "process-paper-v1.json"


@pytest.mark.contract
def test_decodes_neutral_process_paper_fixture() -> None:
    command, payload_hash = decode_command(FIXTURE.read_bytes())

    assert command.messageType is MessageType.PROCESS_PAPER
    assert command.aggregateId == command.data.processingRunId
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
