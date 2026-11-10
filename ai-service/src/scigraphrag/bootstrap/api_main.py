"""FastAPI process bootstrap.

Internal graph routes are introduced by their owning tasks. AI-001 deliberately
exposes no product or management endpoint.
"""

import uvicorn
from fastapi import FastAPI

from scigraphrag import __version__


def create_app() -> FastAPI:
    """Create the private AI API application without importing worker runtime code."""
    return FastAPI(
        title="SciGraphRAG AI API",
        version=__version__,
        docs_url=None,
        redoc_url=None,
        openapi_url=None,
    )


app = create_app()


def main() -> None:
    """Run the private API entrypoint for local or container orchestration."""
    uvicorn.run(
        "scigraphrag.bootstrap.api_main:app",
        # Exposure is restricted by the private deployment network.
        host="0.0.0.0",
        port=8000,
    )


if __name__ == "__main__":
    main()
