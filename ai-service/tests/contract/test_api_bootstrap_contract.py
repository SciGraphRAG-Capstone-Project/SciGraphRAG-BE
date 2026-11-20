from unittest.mock import patch

import pytest
from fastapi import FastAPI

from scigraphrag.bootstrap import api_main


@pytest.mark.contract
def test_creates_private_api_without_premature_routes() -> None:
    with patch.dict("os.environ", {"AI_API_LOCAL_DOCS_ENABLED": "false"}):
        application = api_main.create_app()

    assert isinstance(application, FastAPI)
    assert application.title == "SciGraphRAG AI API"
    assert application.docs_url is None
    assert application.redoc_url is None
    assert application.openapi_url is None
    assert application.openapi()["paths"] == {}


@pytest.mark.contract
def test_local_docs_are_opt_in_and_expose_no_routes() -> None:
    with patch.dict("os.environ", {"AI_API_LOCAL_DOCS_ENABLED": "true"}):
        application = api_main.create_app()

    assert application.docs_url == "/docs"
    assert application.openapi_url == "/openapi.json"
    assert application.openapi()["paths"] == {}
