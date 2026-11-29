from hashlib import sha256
from io import BytesIO
from pathlib import Path
from typing import Any

import pytest
from botocore.exceptions import ClientError  # type: ignore[import-untyped]

from scigraphrag.application.dto.processing_message import ObjectReference
from scigraphrag.application.ports.outbound.artifact_store import ArtifactIntegrityError
from scigraphrag.infrastructure.object_storage.s3_artifact_store import S3ArtifactStore


class FakeS3:
    def __init__(
        self,
        body: bytes,
        content_type: str = "application/pdf",
        metadata: dict[str, str] | None = None,
    ) -> None:
        self.body = body
        self.content_type = content_type
        self.metadata = metadata or {}
        self.put: dict[str, Any] | None = None

    def get_object(self, **kwargs: object) -> dict[str, object]:
        return {
            "Body": BytesIO(self.body),
            "ContentType": self.content_type,
            "Metadata": self.metadata,
        }

    def put_object(self, **kwargs: Any) -> None:
        self.put = kwargs


class MissingS3(FakeS3):
    def get_object(self, **kwargs: object) -> dict[str, object]:
        raise ClientError({"Error": {"Code": "NoSuchKey"}}, "GetObject")


def _store(client: FakeS3) -> S3ArtifactStore:
    store = object.__new__(S3ArtifactStore)
    store._bucket = "test"
    store._client = client
    return store


@pytest.mark.unit
def test_download_verifies_checksum_size_and_content_type(tmp_path: Path) -> None:
    body = b"%PDF-1.7 test"
    reference = ObjectReference(
        key="source.pdf",
        sha256="eddc31937fbdaf708e866af0d20b9fb8c79dd001881c8a11e4c617f2882e779f",
        contentType="application/pdf",
        sizeBytes=len(body),
    )

    _store(FakeS3(body)).download_verified(reference, tmp_path / "source.pdf")

    assert (tmp_path / "source.pdf").read_bytes() == body


@pytest.mark.unit
def test_download_rejects_checksum_mismatch(tmp_path: Path) -> None:
    reference = ObjectReference(
        key="source.pdf",
        sha256="a" * 64,
        contentType="application/pdf",
        sizeBytes=3,
    )

    with pytest.raises(ArtifactIntegrityError, match="checksum"):
        _store(FakeS3(b"pdf")).download_verified(reference, tmp_path / "source.pdf")


@pytest.mark.unit
def test_put_json_returns_integrity_metadata() -> None:
    client = FakeS3(b"")
    reference = _store(client).put_json("artifact.json", {"value": "ok"})

    assert reference.contentType == "application/json"
    assert reference.sizeBytes > 0
    assert len(reference.sha256) == 64
    assert client.put is not None
    assert client.put["Metadata"] == {"sha256": reference.sha256}


@pytest.mark.unit
def test_reads_optional_json_only_when_metadata_checksum_matches() -> None:
    body = b'{"value":"ok"}'
    digest = sha256(body).hexdigest()
    client = FakeS3(body, "application/json", {"sha256": digest})

    assert _store(client).get_json_if_exists_verified("checkpoint.json") == {"value": "ok"}


@pytest.mark.unit
def test_optional_json_returns_none_when_checkpoint_does_not_exist() -> None:
    assert _store(MissingS3(b"")).get_json_if_exists_verified("checkpoint.json") is None
