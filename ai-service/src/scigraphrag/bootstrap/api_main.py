"""FastAPI process bootstrap.

Internal graph routes are introduced by their owning tasks. AI-001 deliberately
exposes no product or management endpoint.
"""

import os

import uvicorn
from fastapi import FastAPI

from scigraphrag import __version__
from scigraphrag.bootstrap.graph_routes import GRAPH_ERRORS, graph_error_response, router


def create_app() -> FastAPI:
    """Create the private AI API application without importing worker runtime code."""
    local_docs_enabled = os.environ.get("AI_API_LOCAL_DOCS_ENABLED", "false").lower() == "true"
    application = FastAPI(
        title="SciGraphRAG AI API",
        version=__version__,
        docs_url="/docs" if local_docs_enabled else None,
        redoc_url=None,
        openapi_url="/openapi.json" if local_docs_enabled else None,
    )
    application.include_router(router)
    for error_type in GRAPH_ERRORS:
        application.add_exception_handler(
            error_type,
            lambda request, error: graph_error_response(request, error),
        )

    @application.get("/internal/health", include_in_schema=False)
    def health() -> dict[str, str]:
        return {"status": "UP"}

    return application


app = create_app()


def main() -> None:
    """Run the private API entrypoint for local or container orchestration."""
    uvicorn.run(
        "scigraphrag.bootstrap.api_main:app",
        host=os.environ.get("AI_API_HOST", "127.0.0.1"),
        port=int(os.environ.get("AI_API_PORT", "8082")),
    )


if __name__ == "__main__":
    main()
