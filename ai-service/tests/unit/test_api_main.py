import pytest
import uvicorn

from scigraphrag.bootstrap import api_main


@pytest.mark.unit
def test_api_console_entrypoint_runs_uvicorn_with_private_app(
    monkeypatch: pytest.MonkeyPatch,
) -> None:
    invocation: dict[str, object] = {}

    def capture_run(app: str, *, host: str, port: int) -> None:
        invocation.update(app=app, host=host, port=port)

    monkeypatch.setattr(uvicorn, "run", capture_run)
    monkeypatch.delenv("AI_API_HOST", raising=False)
    monkeypatch.delenv("AI_API_PORT", raising=False)

    api_main.main()

    assert invocation == {
        "app": "scigraphrag.bootstrap.api_main:app",
        "host": "127.0.0.1",
        "port": 8082,
    }
