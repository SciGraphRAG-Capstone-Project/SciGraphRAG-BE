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

    def capture_bootstrap() -> worker_main.WorkerBootstrap:
        nonlocal initialized
        initialized = True
        return worker_main.WorkerBootstrap("scigraphrag-ai-worker", "worker")

    monkeypatch.setattr(worker_main, "create_worker_bootstrap", capture_bootstrap)

    worker_main.main()

    assert initialized
