# AI Service

Python 3.12 project for the private FastAPI AI API and the durable AI Worker defined by
`STRUCT-D05`. The two runtimes share application, domain, pipeline, and infrastructure code but
have independent process entrypoints. AI-001 contains only the package and process bootstrap;
scientific parsing, messaging, and graph behavior remain owned by their later tasks and gates.

## Local quality gate

```bash
uv sync --frozen
uv run ruff format --check .
uv run ruff check .
uv run mypy src
uv run pytest -m "not integration and not slow and not external" --cov
uv run pytest -m "integration or contract" --cov-append
```

On Windows hosts where Application Control blocks generated console launchers, invoke the same
locked tools as modules: `uv run python -m mypy src` and `uv run python -m pytest ...`.

The API can be started with `uv run scigraphrag-ai-api`. It exposes no route until an owning
Internal REST task implements the authoritative contract. The `scigraphrag-ai-worker` command is
an import/package smoke boundary only until AI-201 adds the RabbitMQ run loop; it never opens an
HTTP listener.
