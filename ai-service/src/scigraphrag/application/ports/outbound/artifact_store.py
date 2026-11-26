"""Object-storage ports for immutable processing inputs and artifacts."""

from pathlib import Path
from typing import Protocol

from scigraphrag.application.dto.processing_message import ObjectReference
from scigraphrag.pipeline.source.artifact import JsonObject


class ArtifactIntegrityError(RuntimeError):
    """Raised when object metadata or bytes do not match the immutable reference."""


class SourceObjectStore(Protocol):
    def download_verified(self, reference: ObjectReference, destination: Path) -> None: ...


class ArtifactStore(Protocol):
    def put_json(self, key: str, value: JsonObject) -> ObjectReference: ...
