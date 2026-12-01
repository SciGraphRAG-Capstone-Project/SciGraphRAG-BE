import pytest

from scigraphrag.application.ports.outbound.graph_repository import GraphValidationError
from scigraphrag.bootstrap.graph_routes import _translate


@pytest.mark.unit
def test_embedding_mismatch_has_actionable_error_code() -> None:
    status, code, message = _translate(
        GraphValidationError("query/document embedding compatibility preflight failed")
    )

    assert status == 422
    assert code == "GRAPH_EMBEDDING_INCOMPATIBLE"
    assert "vector size" in message
