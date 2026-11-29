"""Checksum-enforcing S3-compatible immutable artifact adapter."""

import json
from hashlib import sha256
from pathlib import Path
from typing import Any

import boto3  # type: ignore[import-untyped]
from botocore.exceptions import ClientError  # type: ignore[import-untyped]

from scigraphrag.application.dto.processing_message import ObjectReference
from scigraphrag.application.ports.outbound.artifact_store import ArtifactIntegrityError
from scigraphrag.pipeline.source.artifact import JsonObject


class S3ArtifactStore:
    def __init__(
        self,
        *,
        bucket: str,
        endpoint_url: str | None = None,
        region_name: str | None = None,
    ) -> None:
        self._bucket = bucket
        self._client: Any = boto3.client("s3", endpoint_url=endpoint_url, region_name=region_name)

    def download_verified(self, reference: ObjectReference, destination: Path) -> None:
        response = self._client.get_object(Bucket=self._bucket, Key=reference.key)
        body = response["Body"]
        digest = sha256()
        size = 0
        with destination.open("wb") as target:
            while chunk := body.read(1024 * 1024):
                digest.update(chunk)
                size += len(chunk)
                target.write(chunk)
        content_type = response.get("ContentType")
        if size != reference.sizeBytes:
            raise ArtifactIntegrityError("source object size does not match message reference")
        if digest.hexdigest() != reference.sha256:
            raise ArtifactIntegrityError("source object checksum does not match message reference")
        if content_type != reference.contentType:
            raise ArtifactIntegrityError(
                "source object content type does not match message reference"
            )

    def put_json(self, key: str, value: JsonObject) -> ObjectReference:
        body = json.dumps(value, ensure_ascii=False, separators=(",", ":"), sort_keys=True).encode(
            "utf-8"
        )
        digest = sha256(body).hexdigest()
        try:
            self._client.put_object(
                Bucket=self._bucket,
                Key=key,
                Body=body,
                ContentType="application/json",
                Metadata={"sha256": digest},
                IfNoneMatch="*",
            )
        except ClientError as error:
            code = str(error.response.get("Error", {}).get("Code", ""))
            if code not in {"412", "PreconditionFailed"}:
                raise
            existing = self._client.head_object(Bucket=self._bucket, Key=key)
            if (
                existing.get("ContentLength") != len(body)
                or existing.get("ContentType") != "application/json"
                or existing.get("Metadata", {}).get("sha256") != digest
            ):
                raise ArtifactIntegrityError(
                    "immutable artifact key already exists with different content"
                ) from error
        return ObjectReference(
            key=key,
            sha256=digest,
            contentType="application/json",
            sizeBytes=len(body),
        )

    def get_json_verified(self, key: str, expected_sha256: str) -> JsonObject:
        """Read immutable JSON and verify both bytes and object metadata when present."""
        response = self._client.get_object(Bucket=self._bucket, Key=key)
        return self._decode_json_response(
            response, expected_sha256=expected_sha256, require_metadata=False
        )

    def get_json_if_exists_verified(self, key: str) -> JsonObject | None:
        """Read optional immutable JSON, verifying its bytes against stored metadata."""
        try:
            response = self._client.get_object(Bucket=self._bucket, Key=key)
        except ClientError as error:
            code = str(error.response.get("Error", {}).get("Code", ""))
            if code in {"404", "NoSuchKey", "NotFound"}:
                return None
            raise
        return self._decode_json_response(response, expected_sha256=None, require_metadata=True)

    @staticmethod
    def _decode_json_response(
        response: dict[str, Any], *, expected_sha256: str | None, require_metadata: bool
    ) -> JsonObject:
        if response.get("ContentType") != "application/json":
            raise ArtifactIntegrityError("JSON artifact has an unexpected content type")
        body = response["Body"].read()
        actual = sha256(body).hexdigest()
        metadata_hash = response.get("Metadata", {}).get("sha256")
        if (
            (expected_sha256 is not None and actual != expected_sha256)
            or (metadata_hash is not None and metadata_hash != actual)
            or (require_metadata and metadata_hash is None)
        ):
            raise ArtifactIntegrityError(
                "JSON artifact checksum does not match immutable reference"
            )
        try:
            value = json.loads(body.decode("utf-8"))
        except (UnicodeDecodeError, json.JSONDecodeError) as error:
            raise ArtifactIntegrityError("JSON artifact is malformed") from error
        if not isinstance(value, dict) or any(not isinstance(name, str) for name in value):
            raise ArtifactIntegrityError("JSON artifact root must be an object")
        return value
