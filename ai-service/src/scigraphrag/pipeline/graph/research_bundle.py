"""Immutable SciGraph K8 artifact bundle for Project-scoped object storage."""

from __future__ import annotations

import base64
import binascii
import io
from hashlib import sha256
from pathlib import Path
from uuid import UUID
from zipfile import ZIP_DEFLATED, BadZipFile, ZipFile

from scigraph.io.artifact import FILES
from scigraphrag.pipeline.source.artifact import JsonObject

_NAMES = frozenset(FILES.values())
_MAX_UNCOMPRESSED_BYTES = 1024 * 1024 * 1024


def research_bundle_key(project_id: UUID, build_id: UUID) -> str:
    return f"projects/{project_id}/builds/{build_id}/scigraph-full/artifact.json"


def bundle_research_artifact(
    directory: Path, project_id: UUID, build_id: UUID, manifest_hash: str
) -> JsonObject:
    buffer = io.BytesIO()
    with ZipFile(buffer, "w", compression=ZIP_DEFLATED) as archive:
        for name in sorted(_NAMES):
            path = directory / name
            if not path.is_file():
                raise ValueError(f"SciGraph K8 artifact is missing {name}")
            archive.write(path, arcname=name)
    payload = buffer.getvalue()
    return {
        "format": "scigraph-full-artifact-v1",
        "projectId": str(project_id),
        "buildId": str(build_id),
        "manifestHash": manifest_hash,
        "zipSha256": sha256(payload).hexdigest(),
        "zipBase64": base64.b64encode(payload).decode("ascii"),
    }


def restore_research_artifact(
    value: JsonObject,
    directory: Path,
    project_id: UUID,
    build_id: UUID,
    manifest_hash: str | None = None,
) -> None:
    if (
        value.get("format") != "scigraph-full-artifact-v1"
        or value.get("projectId") != str(project_id)
        or value.get("buildId") != str(build_id)
        or (manifest_hash is not None and value.get("manifestHash") != manifest_hash)
    ):
        raise ValueError("SciGraph artifact bundle belongs to a different Project/build")
    encoded = value.get("zipBase64")
    if not isinstance(encoded, str):
        raise ValueError("SciGraph artifact bundle has no ZIP payload")
    try:
        payload = base64.b64decode(encoded, validate=True)
    except (ValueError, binascii.Error) as error:
        raise ValueError("SciGraph artifact bundle has invalid base64") from error
    if sha256(payload).hexdigest() != value.get("zipSha256"):
        raise ValueError("SciGraph artifact bundle checksum differs")
    try:
        with ZipFile(io.BytesIO(payload)) as archive:
            members = archive.infolist()
            if (
                len(members) != len(_NAMES)
                or {item.filename for item in members} != _NAMES
                or sum(item.file_size for item in members) > _MAX_UNCOMPRESSED_BYTES
            ):
                raise ValueError("SciGraph artifact bundle has invalid files or size")
            directory.mkdir(parents=True, exist_ok=True)
            for item in members:
                (directory / item.filename).write_bytes(archive.read(item))
    except BadZipFile as error:
        raise ValueError("SciGraph artifact bundle has invalid ZIP data") from error
