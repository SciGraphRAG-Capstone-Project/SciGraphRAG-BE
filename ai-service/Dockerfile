# syntax=docker/dockerfile:1

ARG PYTHON_IMAGE=python:3.12-slim-trixie

FROM ${PYTHON_IMAGE} AS builder

COPY --from=ghcr.io/astral-sh/uv:0.13.9 /uv /uvx /bin/

ENV UV_COMPILE_BYTECODE=1 \
    UV_LINK_MODE=copy \
    UV_PYTHON_DOWNLOADS=0

WORKDIR /app

COPY pyproject.toml uv.lock README.md ./

RUN uv sync --locked --no-dev --no-install-project

COPY src ./src
COPY prompts ./prompts

RUN uv sync --locked --no-dev --no-editable

# The research predicate-key model is fixed to spaCy 3.7 / NumPy 1.
# Docling VLM in the main environment requires NumPy 2, so keep these interpreters isolated.
RUN uv venv /app/.spacy-venv \
    && uv pip install --python /app/.spacy-venv/bin/python \
       'spacy==3.7.5' 'numpy<2' 'typer==0.12.5' 'click==8.1.8' \
       'weasel==0.4.1' 'pydantic==2.14.3' 'PyYAML==6.0.3' \
       'https://github.com/explosion/spacy-models/releases/download/en_core_web_sm-3.7.1/en_core_web_sm-3.7.1-py3-none-any.whl' \
    && /app/.spacy-venv/bin/python -c "import spacy; spacy.load('en_core_web_sm')"

FROM ${PYTHON_IMAGE} AS runtime

ENV PATH="/app/.venv/bin:$PATH" \
    PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1

RUN groupadd --system scigraphrag \
    && useradd --system --gid scigraphrag --create-home scigraphrag \
    && mkdir -p /var/lib/scigraphrag/builds \
    && chown -R scigraphrag:scigraphrag /var/lib/scigraphrag

WORKDIR /app

COPY --from=builder --chown=scigraphrag:scigraphrag /app/.venv /app/.venv
COPY --from=builder --chown=scigraphrag:scigraphrag /app/.spacy-venv /app/.spacy-venv
COPY --from=builder --chown=scigraphrag:scigraphrag /app/src/scigraph /app/src/scigraph
COPY --from=builder --chown=scigraphrag:scigraphrag /app/prompts /app/prompts

USER scigraphrag

EXPOSE 8000

CMD ["scigraphrag-ai-api"]
