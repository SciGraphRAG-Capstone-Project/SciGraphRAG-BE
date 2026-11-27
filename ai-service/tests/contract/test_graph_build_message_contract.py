import json
from pathlib import Path

import pytest

from scigraphrag.application.dto.graph_build_message import (
    GraphBuildCommand,
    GraphBuildResultEvent,
)
from scigraphrag.infrastructure.rabbitmq.graph_build_consumer import decode_graph_build

FIXTURES = Path(__file__).with_name("fixtures")


@pytest.mark.contract
def test_decodes_core_build_graph_v1_fixture_without_contract_drift() -> None:
    body = (FIXTURES / "build-graph-v1.json").read_bytes()

    command, payload_hash = decode_graph_build(body)

    assert command.messageType == "BUILD_GRAPH"
    assert command.aggregateId == command.data.buildId
    assert command.data.manifestObjectKey.startswith(f"projects/{command.data.projectId}/builds/")
    assert len(payload_hash) == 64


@pytest.mark.contract
def test_validates_ai_graph_built_v1_fixture_consumed_by_core() -> None:
    value = json.loads((FIXTURES / "graph-built-v1.json").read_text(encoding="utf-8"))

    event = GraphBuildResultEvent.model_validate(value)

    assert event.messageType == "GRAPH_BUILT"
    assert event.aggregateId == event.data.buildId


@pytest.mark.contract
def test_rejects_cross_project_manifest_key() -> None:
    value = json.loads((FIXTURES / "build-graph-v1.json").read_text(encoding="utf-8"))
    value["data"]["manifestObjectKey"] = "projects/other/builds/other/input-manifest.json"

    with pytest.raises(ValueError, match="manifestObjectKey"):
        GraphBuildCommand.model_validate(value)
