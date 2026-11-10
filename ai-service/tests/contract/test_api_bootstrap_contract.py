import pytest
from fastapi import FastAPI

from scigraphrag.bootstrap import api_main


@pytest.mark.contract
def test_creates_private_api_without_premature_routes() -> None:
    application = api_main.create_app()

    assert isinstance(application, FastAPI)
    assert application.title == "SciGraphRAG AI API"
    assert application.docs_url is None
    assert application.redoc_url is None
    assert application.openapi_url is None
    assert application.openapi()["paths"] == {}
