import json
from hashlib import sha256
from pathlib import Path

import pytest

from scigraphrag.application.dto.processing_message import ObjectReference
from scigraphrag.application.use_cases.process_paper import ProcessPaper
from scigraphrag.infrastructure.rabbitmq.consumer import decode_command
from scigraphrag.pipeline.source.artifact import (
    CanonicalParseArtifact,
    JsonObject,
    PdfParseRequest,
    RawParsedElement,
    build_canonical_artifact,
    build_parser_manifest,
)

FIXTURE = Path(__file__).parents[1] / "contract" / "fixtures" / "process-paper-v1.json"


class FakeParser:
    def parse(self, request: PdfParseRequest) -> CanonicalParseArtifact:
        return build_canonical_artifact(
            request=request,
            source_sha256="a" * 64,
            docling_document={"name": "paper", "texts": []},
            raw_elements=[
                RawParsedElement(
                    "text",
                    "Machine-readable scientific evidence.",
                    (1,),
                    "#/texts/0",
                )
            ],
            parser_manifest=build_parser_manifest(
                parser="test-parser",
                packages={"test-parser": "1"},
                configuration={"doOcr": False},
            ),
            conversion_status="success",
            issues=(),
        )


class FakeSourceStore:
    def __init__(self) -> None:
        self.reference: ObjectReference | None = None

    def download_verified(self, reference: ObjectReference, destination: Path) -> None:
        self.reference = reference
        destination.write_bytes(b"%PDF-1.7 test")


class FakeArtifactStore:
    def __init__(self) -> None:
        self.keys: list[str] = []

    def put_json(self, key: str, value: JsonObject) -> ObjectReference:
        self.keys.append(key)
        body = json.dumps(value, ensure_ascii=False, separators=(",", ":"), sort_keys=True).encode()
        return ObjectReference(
            key=key,
            sha256=sha256(body).hexdigest(),
            contentType="application/json",
            sizeBytes=len(body),
        )


@pytest.mark.unit
def test_processes_source_into_immutable_parse_and_chunk_artifacts() -> None:
    command, _ = decode_command(FIXTURE.read_bytes())
    sources = FakeSourceStore()
    artifacts = FakeArtifactStore()

    outcome = ProcessPaper(FakeParser(), sources, artifacts).execute(command)

    prefix = (
        f"projects/{command.data.projectId}/papers/{command.data.paperId}/processing/"
        f"{command.data.processingRunId}"
    )
    assert artifacts.keys == [
        f"{prefix}/parse-artifact.json",
        f"{prefix}/chunk-artifact.json",
    ]
    assert sources.reference == command.data.sourceObject
    assert outcome.projectId == command.data.projectId
    assert outcome.processingRunId == command.data.processingRunId
    assert outcome.sourceSha256 == command.data.sourceObject.sha256
    assert len(outcome.parseArtifactSha256) == 64
    assert len(outcome.chunkArtifactSha256) == 64
    assert outcome.parseArtifactSha256 != outcome.parseArtifact.sha256
    assert outcome.chunkArtifactSha256 != outcome.chunkArtifact.sha256
    assert outcome.conversionStatus == "success"
