import pytest

from scigraphrag.bootstrap.worker_config import WorkerSettings


@pytest.fixture
def required_worker_environment(monkeypatch: pytest.MonkeyPatch) -> None:
    values = {
        "AI_RABBITMQ_URL": "amqp://worker:secret@rabbitmq/",
        "AI_NEO4J_URI": "bolt://neo4j:7687",
        "AI_NEO4J_USERNAME": "neo4j",
        "AI_NEO4J_PASSWORD": "secret",
        "AI_SOURCE_S3_BUCKET": "core-sources",
        "AI_ARTIFACT_S3_BUCKET": "ai-artifacts",
    }
    for name, value in values.items():
        monkeypatch.setenv(name, value)


@pytest.mark.unit
def test_uses_separate_source_and_artifact_buckets(
    required_worker_environment: None,
) -> None:
    settings = WorkerSettings.from_environment()

    assert settings.source_s3_bucket == "core-sources"
    assert settings.artifact_s3_bucket == "ai-artifacts"


@pytest.mark.unit
@pytest.mark.parametrize("missing", ["AI_SOURCE_S3_BUCKET", "AI_ARTIFACT_S3_BUCKET"])
def test_requires_both_bucket_settings(
    required_worker_environment: None,
    monkeypatch: pytest.MonkeyPatch,
    missing: str,
) -> None:
    monkeypatch.delenv(missing)

    with pytest.raises(RuntimeError, match=missing):
        WorkerSettings.from_environment()
