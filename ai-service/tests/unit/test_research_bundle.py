"""K8 research artifact persistence keeps every file and Project/build scope."""

from uuid import uuid4

import pytest

from scigraph.io.artifact import FILES
from scigraphrag.pipeline.graph.research_bundle import (
    bundle_research_artifact,
    restore_research_artifact,
)


@pytest.mark.unit
def test_bundle_round_trip_and_scope_guard(tmp_path) -> None:
    source = tmp_path / "source"
    source.mkdir()
    for name in FILES.values():
        (source / name).write_bytes(f"content:{name}".encode())
    project_id, build_id = uuid4(), uuid4()
    value = bundle_research_artifact(source, project_id, build_id, "a" * 64)

    with pytest.raises(ValueError, match="different Project/build"):
        restore_research_artifact(value, tmp_path / "wrong", uuid4(), build_id)
    restored = tmp_path / "restored"
    restore_research_artifact(value, restored, project_id, build_id, "a" * 64)
    assert {path.name: path.read_bytes() for path in restored.iterdir()} == {
        path.name: path.read_bytes() for path in source.iterdir()
    }

    value["zipSha256"] = "0" * 64
    with pytest.raises(ValueError, match="checksum"):
        restore_research_artifact(value, tmp_path / "tampered", project_id, build_id)
