import pytest

from scigraphrag.bootstrap import worker_main


@pytest.mark.unit
def test_creates_non_http_worker_bootstrap() -> None:
    bootstrap = worker_main.create_worker_bootstrap()

    assert bootstrap.service_name == "scigraphrag-ai-worker"
    assert bootstrap.runtime == "worker"


@pytest.mark.unit
def test_worker_console_entrypoint_initializes_bootstrap(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    initialized = False
    ran = False

    def capture_bootstrap() -> worker_main.WorkerBootstrap:
        nonlocal initialized
        initialized = True
        return worker_main.WorkerBootstrap("scigraphrag-ai-worker", "worker")

    monkeypatch.setattr(worker_main, "create_worker_bootstrap", capture_bootstrap)

    async def capture_run(_settings: object) -> None:
        nonlocal ran
        ran = True

    monkeypatch.setattr(worker_main, "run_worker", capture_run)
    monkeypatch.setenv("AI_RABBITMQ_URL", "amqp://guest:guest@localhost/")
    monkeypatch.setenv("AI_NEO4J_URI", "neo4j://localhost:7687")
    monkeypatch.setenv("AI_NEO4J_USERNAME", "neo4j")
    monkeypatch.setenv("AI_NEO4J_PASSWORD", "test-password")
    monkeypatch.setenv("AI_SOURCE_S3_BUCKET", "test-source-bucket")
    monkeypatch.setenv("AI_ARTIFACT_S3_BUCKET", "test-artifact-bucket")

    worker_main.main()

    assert initialized
    assert ran
