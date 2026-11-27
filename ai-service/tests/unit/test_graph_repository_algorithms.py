import pytest

from scigraphrag.application.ports.outbound.graph_repository import GraphValidationError
from scigraphrag.infrastructure.neo4j.graph_repository import (
    _decode_cursor,
    _jaro_winkler,
    _normalized_name,
)


@pytest.mark.unit
def test_root_name_normalization_and_jaro_winkler_are_deterministic() -> None:
    assert _normalized_name("  Aspirin   Therapy ") == "aspirin therapy"
    assert _jaro_winkler("aspirin", "aspirin") == 1.0
    assert _jaro_winkler("", "aspirin") == 0.0
    assert _jaro_winkler("aspirin", "asprin") > 0.82
    assert _jaro_winkler("aspirin", "zinc") < 0.82


@pytest.mark.unit
def test_hidden_path_cursor_is_versioned_and_fail_closed() -> None:
    assert _decode_cursor(None) == 0
    assert _decode_cursor("v1:20") == 20

    for unsupported in ("20", "v2:20", "v1:-1", "v1:value"):
        with pytest.raises(GraphValidationError, match="unsupported hidden-path cursor"):
            _decode_cursor(unsupported)
