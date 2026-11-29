import logging
from typing import Any, cast

import pytest
from fastapi import FastAPI
from fastapi.testclient import TestClient

from scigraphrag.application.ports.outbound.model_provider import PermanentModelProviderError
from scigraphrag.bootstrap.api_main import create_app

PROJECT_ID = "10000000-0000-4000-8000-000000000001"
BUILD_ID = "10000000-0000-4000-8000-000000000002"
USER_ID = "10000000-0000-4000-8000-000000000003"
MEMBER_ID = "10000000-0000-4000-8000-000000000004"
CORRELATION_ID = "10000000-0000-4000-8000-000000000005"


class FakeGraphResearch:
    def query(self, request: Any) -> dict[str, Any]:
        return {"buildId": str(request.buildId), "nodes": [], "edges": [], "truncated": False}

    def evidence(self, request: Any) -> dict[str, Any]:
        return {
            "buildId": str(request.buildId),
            "targetType": request.targetType,
            "targetId": str(request.targetId),
            "evidence": [],
            "assertions": [],
        }

    def qa(self, request: Any) -> dict[str, Any]:
        return {
            "resultId": str(request.resultId),
            "buildId": str(request.buildId),
            "outcome": "INSUFFICIENT_EVIDENCE",
            "citations": [],
        }

    def hidden_paths(self, request: Any) -> dict[str, Any]:
        return {
            "resultId": str(request.resultId),
            "buildId": str(request.buildId),
            "outcome": "NO_GROUNDED_PATH",
            "paths": [],
            "hasMore": False,
            "methodId": "research-v1:test",
        }

    def hidden_path_overview(self, request: Any) -> dict[str, Any]:
        return {
            "resultId": str(request.resultId),
            "buildId": str(request.buildId),
            "outcome": "NO_GROUNDED_PATH",
            "paths": [],
            "hasMore": False,
            "methodId": "research-v1:test",
        }

    def assertions(self, request: Any) -> dict[str, Any]:
        return {
            "items": [],
            "page": {
                "page": request.page,
                "size": request.size,
                "totalElements": 0,
                "totalPages": 0,
                "first": True,
                "last": True,
            },
        }

    def curate(self, request: Any) -> dict[str, Any]:
        return {"actionId": str(request.actionId), "status": "APPLIED"}

    def validate_finding(self, request: Any) -> dict[str, Any]:
        return {
            "findingId": str(request.findingId),
            "currentValidity": "STILL_SUPPORTED",
            "checkedAt": "2026-11-27T00:00:00Z",
        }


class FailingGraphResearch(FakeGraphResearch):
    def qa(self, request: Any) -> dict[str, Any]:
        raise PermanentModelProviderError("model provider rejected request with HTTP 400")


def _client(monkeypatch: pytest.MonkeyPatch) -> TestClient:
    monkeypatch.setenv("AI_CORE_SERVICE_TOKEN", "contract-only-service-token")
    app = create_app()
    app.state.graph_research = FakeGraphResearch()
    return TestClient(app)


def _scope() -> dict[str, str]:
    return {
        "correlationId": CORRELATION_ID,
        "projectId": PROJECT_ID,
        "requestedByUserId": USER_ID,
        "requestedByMemberId": MEMBER_ID,
        "buildId": BUILD_ID,
    }


@pytest.mark.contract
def test_internal_routes_deny_missing_service_identity(monkeypatch: pytest.MonkeyPatch) -> None:
    response = _client(monkeypatch).post(
        "/internal/v1/graph/query", json={**_scope(), "queryType": "SEARCH", "text": "aspirin"}
    )

    assert response.status_code == 401


@pytest.mark.contract
def test_core_graph_request_and_envelope_are_compatible(monkeypatch: pytest.MonkeyPatch) -> None:
    response = _client(monkeypatch).post(
        "/internal/v1/graph/query",
        headers={"X-Service-Token": "contract-only-service-token"},
        json={**_scope(), "queryType": "SEARCH", "text": "aspirin"},
    )

    assert response.status_code == 200
    assert response.json() == {
        "code": 200,
        "message": "Graph query completed",
        "data": {"buildId": BUILD_ID, "nodes": [], "edges": [], "truncated": False},
    }


@pytest.mark.contract
def test_blank_search_browses_the_bounded_active_graph(monkeypatch: pytest.MonkeyPatch) -> None:
    response = _client(monkeypatch).post(
        "/internal/v1/graph/query",
        headers={"X-Service-Token": "contract-only-service-token"},
        json={**_scope(), "queryType": "SEARCH", "text": "", "maxNodes": 100},
    )

    assert response.status_code == 200
    assert response.json() == {
        "code": 200,
        "message": "Graph query completed",
        "data": {"buildId": BUILD_ID, "nodes": [], "edges": [], "truncated": False},
    }


@pytest.mark.contract
def test_model_provider_failure_is_safely_logged(
    monkeypatch: pytest.MonkeyPatch, caplog: pytest.LogCaptureFixture
) -> None:
    client = _client(monkeypatch)
    cast(FastAPI, client.app).state.graph_research = FailingGraphResearch()

    with caplog.at_level(logging.WARNING, logger="scigraphrag.bootstrap.graph_routes"):
        response = client.post(
            "/internal/v1/graph/qa",
            headers={"X-Service-Token": "contract-only-service-token"},
            json={
                **_scope(),
                "resultId": "10000000-0000-4000-8000-000000000006",
                "idempotencyKey": "qa-provider-failure",
                "question": "What is known?",
            },
        )

    assert response.status_code == 503
    assert response.json()["message"] == "Model provider is unavailable"
    assert "PermanentModelProviderError" in caplog.text
    assert "HTTP 400" in caplog.text


@pytest.mark.contract
def test_hidden_path_rejects_unknown_and_invalid_fields(monkeypatch: pytest.MonkeyPatch) -> None:
    payload: dict[str, Any] = {
        **_scope(),
        "resultId": "10000000-0000-4000-8000-000000000006",
        "idempotencyKey": "hidden-path-key",
        "sourceEntityId": "10000000-0000-4000-8000-000000000007",
        "targetEntityId": "10000000-0000-4000-8000-000000000007",
        "maxHops": 2,
        "maxPaths": 10,
        "unexpected": True,
    }
    response = _client(monkeypatch).post(
        "/internal/v1/graph/hidden-paths",
        headers={"X-Service-Token": "contract-only-service-token"},
        json=payload,
    )

    assert response.status_code == 422


@pytest.mark.contract
def test_hidden_path_overview_contract_is_scoped_and_paginated(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    response = _client(monkeypatch).post(
        "/internal/v1/graph/hidden-paths/overview",
        headers={"X-Service-Token": "contract-only-service-token"},
        json={
            **_scope(),
            "resultId": "10000000-0000-4000-8000-000000000006",
            "idempotencyKey": "hidden-overview-key",
            "maxHops": 3,
            "maxPaths": 20,
        },
    )

    assert response.status_code == 200
    assert response.json()["data"]["hasMore"] is False


@pytest.mark.contract
def test_exact_five_curation_actions_are_exposed(monkeypatch: pytest.MonkeyPatch) -> None:
    schema = cast(FastAPI, _client(monkeypatch).app).openapi()
    component = schema["components"]["schemas"]["CurationActionType"]

    assert set(component["enum"]) == {
        "MERGE_EXISTING_ENTITIES",
        "DELETE_EXISTING_ENTITY",
        "DELETE_EXISTING_RELATION",
        "ACCEPT_EXISTING_ASSERTION",
        "WITHDRAW_ACCEPTED_ASSERTION",
    }
