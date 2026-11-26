# AI Service

Python 3.12 project for the private FastAPI AI API and the durable AI Worker defined by
`STRUCT-D05`. The two runtimes share application, domain, pipeline, and infrastructure code but
have independent process entrypoints. AI-001 contains only the package and process bootstrap;
scientific parsing, messaging, and graph behavior remain owned by their later tasks and gates.

## Prerequisites

- Git.
- Python 3.12. Use a system installation signed and allowed by the machine's Application Control
  policy when applicable.
- `uv`. On Windows, install it with `winget install --id astral-sh.uv -e`, restart the terminal,
  then verify with `uv --version`.

Do not create or activate a virtual environment manually. `uv sync` creates the repository-local
`.venv` from the committed lockfile.

## Tool and dependency policy

Developer tools and runtimes are installed on each machine; their binaries are never copied into
or committed to this repository. In particular, do not add `uv.exe`, `uvx.exe`, `uvw.exe`, a Python
installation, `.venv`, downloaded wheels, or package/model caches. The root `.gitignore` excludes
the common local locations for these artifacts.

`uv.lock` is intentionally committed. It is a text dependency manifest, not the `uv` executable;
it allows `uv sync --locked` and CI to install the same reviewed package graph on every machine.
`pyproject.toml` declares the project and direct dependencies, while `uv.lock` records the exact
resolved dependency versions.

Use the installation command in this README to obtain `uv`, and let `uv sync --locked` download
Python packages into the ignored `.venv`. Do not vendor third-party packages into `src/`.

## First setup after clone or pull

Run from the repository root:

```powershell
cd ai-service
uv sync --locked
```

`uv.lock` is committed and must not change during a normal setup. If `uv sync --locked` reports
that the lockfile is stale, do not regenerate it implicitly; confirm that the dependency change is
intentional and belongs to the current task.

## Local quality gate

```powershell
uv sync --locked
uv run ruff format --check .
uv run ruff check .
uv run python -m mypy src
uv run python -m pytest -m "not integration and not slow and not external" --cov
uv run python -m pytest -m "integration or contract" --cov-append
```

Use the module form for mypy and pytest because some Windows Application Control policies allow the
signed Python interpreter but block generated `mypy.exe` and `pytest.exe` launchers. Ruff remains a
standalone tool because it is distributed as a native executable.

The configured coverage threshold is enforced by pytest. A command that collects tests but exits
non-zero is not a passing gate.

To apply formatting intentionally, run `uv run ruff format .`, review `git diff`, and then rerun the
check command. The repository `.gitattributes` keeps Python, TOML, and lock files on LF across
operating systems.

## Run the process entrypoints

Start the private API:

```powershell
uv run scigraphrag-ai-api
```

If the generated console launcher is blocked on Windows, use:

```powershell
uv run python -m uvicorn scigraphrag.bootstrap.api_main:app --host 127.0.0.1 --port 8000
```

The API deliberately exposes no route or OpenAPI document until an owning Internal REST task adds
the authoritative contract.

Run the durable Worker after copying the repository `.env.example` values into your local
environment and starting RabbitMQ, Neo4j, and LocalStack:

```powershell
uv run scigraphrag-ai-worker
```

The Worker validates all required `AI_*` settings at startup, declares the process/retry/DLQ/event
topology, and then runs until interrupted. It never opens an HTTP listener. Commands are accepted
only as versioned neutral JSON; PDFs cross the broker only as S3 object references with SHA-256,
content type, and size. `AI_SOURCE_S3_BUCKET` is the read-only source bucket populated by Core,
while `AI_ARTIFACT_S3_BUCKET` is the AI-owned destination for parse and chunk artifacts. Production
credentials should grant only the corresponding source-read and artifact-write permissions.

AI-201 uses retry delays of 10 seconds, 60 seconds, and 5 minutes before the domain DLQ. It writes
Inbox, TaskExecution, and result Outbox state to Neo4j before acknowledging a command. Result
events are published with broker confirmation from the durable Outbox.

To run the disposable-infrastructure acceptance tests, start the dependency stack and set
`AI201_INTEGRATION=1`, then run:

```powershell
uv run python -m pytest tests/integration/test_ai201_infrastructure.py -vv
```

LocalStack `2026.08.3` requires a valid `LOCALSTACK_AUTH_TOKEN` supplied only through the local
environment. Never commit this token. A missing token must remain a visible integration-test
failure; do not replace the required S3-compatible test with an in-memory mock.

## Container build and smoke checks

Build the shared API/Worker image from this directory:

```powershell
docker build -t scigraphrag-ai-service:test .
```

The current locked Linux graph includes the CUDA-enabled Torch wheel selected by `uv.lock`, so the
first build downloads several gigabytes and the local image is large. Do not replace that wheel
implicitly just to shrink the image: the production CPU/GPU-specific Torch wheel and final base
image digest remain governed by Harness decision `ARCH-P04`.

Run the API with the image's default command:

```powershell
docker run --rm -p 127.0.0.1:8000:8000 scigraphrag-ai-service:test
```

While it is running, `curl.exe -i http://127.0.0.1:8000/openapi.json` must return `404` until an
owning Internal REST task adds the private contract. Stop the container with `Ctrl+C`.

Override the command to smoke-check the Worker bootstrap:

```powershell
docker run --rm --env-file ..\.env scigraphrag-ai-service:test scigraphrag-ai-worker
```

The Worker container remains running while its dependencies are available. The same image serves
both process roles; deployment configuration selects the command, and only the API service
publishes port 8000.

## AI-101 Docling integration checks

Run only the current PDF parser integration suite with:

```powershell
uv run python -m pytest tests/integration/test_docling_pdf_parser.py -vv -s
```

The suite generates minimal, license-free PDF fixtures in pytest's temporary directory.
Machine-readable input must produce a canonical artifact, displayed formulas must produce
canonical LaTeX, and image-only input must be rejected because OCR is disabled.

## Files that belong in Git

Commit intentional changes to `src/`, `tests/`, `pyproject.toml`, `uv.lock`, README files, and
repository configuration such as `.gitattributes`. Do not commit `.venv`, Python caches, coverage
files, pytest temporary directories, IDE settings, logs, or `.env`; the root `.gitignore` excludes
them.

Before committing, review:

```powershell
git status --short
git diff --check
git diff
```

## Troubleshooting

- `uv` is not recognized: restart the terminal after installation and run `Get-Command uv`.
- Python is blocked by Application Control: install an organization-approved/system Python 3.12,
  point `UV_PYTHON` to that executable, set `UV_PYTHON_PREFERENCE=only-system`, recreate `.venv`,
  and use the module commands above. Do not disable the security policy.
- Ruff reports every file as unformatted with an otherwise identical diff: verify LF handling with
  `git check-attr text eol -- ai-service/pyproject.toml` from the repository root, then run Ruff
  format and review the diff.
