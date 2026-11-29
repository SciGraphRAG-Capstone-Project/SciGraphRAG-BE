from unittest.mock import patch

import pytest
from fastapi import FastAPI

from scigraphrag.bootstrap import api_main


@pytest.mark.contract
def test_creates_private_api_with_only_approved_internal_graph_routes() -> None:
    with patch.dict("os.environ", {"AI_API_LOCAL_DOCS_ENABLED": "false"}):
        application = api_main.create_app()

    assert isinstance(application, FastAPI)
    assert application.title == "SciGraphRAG AI API"
    assert application.docs_url is None
    assert application.redoc_url is None
    assert application.openapi_url is None
    assert set(application.openapi()["paths"]) == {
        "/internal/v1/graph/query",
        "/internal/v1/graph/evidence",
        "/internal/v1/graph/qa",
        "/internal/v1/graph/hidden-paths",
        "/internal/v1/graph/hidden-paths/overview",
        "/internal/v1/graph/assertions/search",
        "/internal/v1/graph/curation-actions",
        "/internal/v1/graph/findings/validate",
    }


@pytest.mark.contract
def test_local_docs_are_opt_in_without_exposing_worker_routes() -> None:
    with patch.dict("os.environ", {"AI_API_LOCAL_DOCS_ENABLED": "true"}):
        application = api_main.create_app()

    assert application.docs_url == "/docs"
    assert application.openapi_url == "/openapi.json"
    assert all(path.startswith("/internal/v1/graph/") for path in application.openapi()["paths"])
