"""Private Core-to-AI graph HTTP routes."""

import logging
import os
import secrets
from datetime import UTC, datetime
from typing import Annotated
from uuid import UUID, uuid4

from fastapi import APIRouter, Depends, HTTPException, Request
from fastapi.responses import JSONResponse
from fastapi.security import APIKeyHeader
from pydantic import ValidationError

from scigraphrag.application.dto.graph_api import (
    AssertionSearchRequest,
    CurationRequest,
    EvidenceRequest,
    FindingValidityRequest,
    GraphQueryRequest,
    HiddenPathOverviewRequest,
    HiddenPathRequest,
    QaRequest,
    SuccessEnvelope,
)
from scigraphrag.application.ports.outbound.graph_repository import (
    GraphConflictError,
    GraphScopeNotFoundError,
    GraphValidationError,
)
from scigraphrag.application.ports.outbound.model_provider import ModelProviderError
from scigraphrag.application.use_cases.graph_research import GraphResearch, TraversalBudgetError
from scigraphrag.bootstrap.graph_api_config import create_graph_research

logger = logging.getLogger(__name__)

router = APIRouter(prefix="/internal/v1/graph", tags=["Internal AI"])
service_token = APIKeyHeader(name="X-Service-Token", auto_error=False)


def require_service_token(value: Annotated[str | None, Depends(service_token)]) -> None:
    expected = os.environ.get("AI_CORE_SERVICE_TOKEN", "")
    if not expected or value is None or not secrets.compare_digest(value, expected):
        raise HTTPException(status_code=401, detail="Internal service authentication required")


def graph_research(request: Request) -> GraphResearch:
    existing = getattr(request.app.state, "graph_research", None)
    if isinstance(existing, GraphResearch) or existing is not None:
        return existing
    try:
        created, repository = create_graph_research()
    except RuntimeError as error:
        raise HTTPException(status_code=503, detail="AI graph runtime is not configured") from error
    request.app.state.graph_research = created
    request.app.state.graph_repository = repository
    return created


Service = Annotated[GraphResearch, Depends(graph_research)]
Secured = Annotated[None, Depends(require_service_token)]


@router.post("/query", response_model=SuccessEnvelope, operation_id="internalQueryGraph")
def query_graph(body: GraphQueryRequest, service: Service, _auth: Secured) -> SuccessEnvelope:
    return SuccessEnvelope(message="Graph query completed", data=service.query(body))


@router.post("/evidence", response_model=SuccessEnvelope, operation_id="internalGetGraphEvidence")
def graph_evidence(body: EvidenceRequest, service: Service, _auth: Secured) -> SuccessEnvelope:
    return SuccessEnvelope(message="Graph evidence resolved", data=service.evidence(body))


@router.post("/qa", response_model=SuccessEnvelope, operation_id="internalAskGraph")
def graph_qa(body: QaRequest, service: Service, _auth: Secured) -> SuccessEnvelope:
    return SuccessEnvelope(message="Graph QA completed", data=service.qa(body))


@router.post(
    "/hidden-paths",
    response_model=SuccessEnvelope,
    operation_id="internalDiscoverHiddenPaths",
)
def hidden_paths(body: HiddenPathRequest, service: Service, _auth: Secured) -> SuccessEnvelope:
    return SuccessEnvelope(message="Hidden paths evaluated", data=service.hidden_paths(body))


@router.post(
    "/hidden-paths/overview",
    response_model=SuccessEnvelope,
    operation_id="internalOverviewHiddenPaths",
)
def hidden_path_overview(
    body: HiddenPathOverviewRequest, service: Service, _auth: Secured
) -> SuccessEnvelope:
    return SuccessEnvelope(
        message="Hidden path overview evaluated", data=service.hidden_path_overview(body)
    )


@router.post(
    "/assertions/search",
    response_model=SuccessEnvelope,
    operation_id="internalSearchGraphAssertions",
)
def assertions(body: AssertionSearchRequest, service: Service, _auth: Secured) -> SuccessEnvelope:
    return SuccessEnvelope(message="Assertions retrieved", data=service.assertions(body))


@router.post(
    "/curation-actions",
    response_model=SuccessEnvelope,
    operation_id="internalApplyGraphCurationAction",
)
def curate(body: CurationRequest, service: Service, _auth: Secured) -> SuccessEnvelope:
    return SuccessEnvelope(message="Curation action evaluated", data=service.curate(body))


@router.post(
    "/findings/validate",
    response_model=SuccessEnvelope,
    operation_id="internalValidateResearchFinding",
)
def validate_finding(
    body: FindingValidityRequest, service: Service, _auth: Secured
) -> SuccessEnvelope:
    return SuccessEnvelope(
        message="Finding validity evaluated", data=service.validate_finding(body)
    )


def graph_error_response(request: Request, error: Exception) -> JSONResponse:
    if isinstance(error, ModelProviderError):
        logger.warning(
            "Graph model provider request failed: %s: %s",
            type(error).__name__,
            error,
        )
    status, code, message = _translate(error)
    correlation = request.headers.get("X-Correlation-ID")
    try:
        correlation_id = str(UUID(correlation)) if correlation else str(uuid4())
    except ValueError:
        correlation_id = str(uuid4())
    return JSONResponse(
        status_code=status,
        content={
            "code": status,
            "errorCode": code,
            "message": message,
            "path": request.url.path,
            "timestamp": datetime.now(UTC).isoformat(),
            "correlationId": correlation_id,
        },
        headers={"X-Correlation-ID": correlation_id},
    )


def _translate(error: Exception) -> tuple[int, str, str]:
    if isinstance(error, GraphScopeNotFoundError):
        return 404, "ACTIVE_BUILD_NOT_FOUND", str(error)
    if isinstance(error, GraphConflictError):
        return 409, "IDEMPOTENCY_CONFLICT", str(error)
    if isinstance(error, GraphValidationError) and "embedding compatibility" in str(error):
        return (
            422,
            "GRAPH_EMBEDDING_INCOMPATIBLE",
            "The active graph uses a different embedding model or vector size",
        )
    if isinstance(error, TraversalBudgetError | GraphValidationError | ValidationError):
        return 422, "VALIDATION_ERROR", str(error)
    if isinstance(error, ModelProviderError):
        return 503, "AI_MODEL_PROVIDER_UNAVAILABLE", "Model provider is unavailable"
    return 500, "INTERNAL_ERROR", "Internal AI service error"


GRAPH_ERRORS: tuple[type[Exception], ...] = (
    GraphScopeNotFoundError,
    GraphConflictError,
    GraphValidationError,
    TraversalBudgetError,
    ModelProviderError,
)
