"""Versioned neutral contract for long-running graph build commands and results."""

from datetime import datetime
from typing import Annotated, Any, Literal
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field, StringConstraints, model_validator

Sha256 = Annotated[str, StringConstraints(pattern=r"^[0-9a-f]{64}$")]


class StrictModel(BaseModel):
    model_config = ConfigDict(extra="forbid", frozen=True)


class GraphBuildData(StrictModel):
    projectId: UUID
    jobId: UUID
    buildId: UUID
    paperManifestId: UUID
    ontologyReleaseId: UUID
    requestedByMemberId: UUID
    manifestObjectKey: Annotated[str, StringConstraints(min_length=1, max_length=1024)]
    manifestHash: Sha256
    reuseArtifactFromBuildId: UUID | None = None

    @model_validator(mode="after")
    def validate_manifest_scope(self) -> "GraphBuildData":
        expected = f"projects/{self.projectId}/builds/{self.buildId}/input-manifest.json"
        if self.manifestObjectKey != expected:
            raise ValueError("manifestObjectKey does not match Project/build scope")
        return self


class GraphBuildCommand(StrictModel):
    messageId: UUID
    messageType: Literal["BUILD_GRAPH", "REBUILD_GRAPH"]
    schemaVersion: Literal[1]
    occurredAt: datetime
    producer: Literal["core-platform-service"]
    correlationId: UUID
    causationId: UUID | None
    aggregateId: UUID
    idempotencyKey: Annotated[str, StringConstraints(min_length=1, max_length=200)]
    data: GraphBuildData

    @model_validator(mode="after")
    def validate_lineage(self) -> "GraphBuildCommand":
        if self.aggregateId != self.data.buildId:
            raise ValueError("aggregateId must equal data.buildId")
        if self.data.reuseArtifactFromBuildId is not None:
            if (
                self.messageType != "REBUILD_GRAPH"
                or self.data.reuseArtifactFromBuildId == self.data.buildId
            ):
                raise ValueError("artifact reuse requires a different failed REBUILD source")
        return self


class ProcessingArtifact(StrictModel):
    runId: UUID
    configId: str
    parseObjectKey: str
    parseSha256: Sha256
    chunkObjectKey: str
    chunkSha256: Sha256


class BuildPaperInput(StrictModel):
    projectPaperId: UUID
    paperId: UUID
    sourceId: UUID
    ingestionRunId: UUID
    objectKey: str
    sha256: Sha256
    processing: ProcessingArtifact


class OntologyTerm(StrictModel):
    code: Annotated[str, StringConstraints(min_length=1, max_length=100)]
    name: Annotated[str, StringConstraints(min_length=1, max_length=200)]
    description: str | None = None


class OntologySnapshot(StrictModel):
    releaseVersion: Annotated[str, StringConstraints(min_length=1, max_length=100)]
    domainPath: Annotated[tuple[OntologyTerm, ...], Field(min_length=1)]
    entityTypes: tuple[OntologyTerm, ...] = ()
    relationTypes: tuple[OntologyTerm, ...] = ()


class GraphBuildManifest(StrictModel):
    schemaVersion: Literal[1]
    projectId: UUID
    buildId: UUID
    requestedByMemberId: UUID
    ontologyReleaseId: UUID
    ontology: OntologySnapshot | None = None
    pipelineConfigId: str
    scientificConfig: dict[str, str]
    papers: Annotated[tuple[BuildPaperInput, ...], Field(min_length=1)]

    @model_validator(mode="after")
    def validate_scope_and_pins(self) -> "GraphBuildManifest":
        if len({paper.paperId for paper in self.papers}) != len(self.papers):
            raise ValueError("build manifest contains duplicate Papers")
        if not self.scientificConfig or any(
            not key.strip() or not value.strip() for key, value in self.scientificConfig.items()
        ):
            raise ValueError("scientificConfig must contain immutable non-blank pins")
        return self


class GraphBuildOutcome(StrictModel):
    projectId: UUID
    jobId: UUID
    buildId: UUID
    manifestHash: Sha256
    artifactGatePassed: bool
    scientificGatePassed: bool
    integrityGatePassed: bool
    retrievalReadinessGatePassed: bool
    qualitySummary: dict[str, Any]


class GraphBuildFailure(StrictModel):
    projectId: UUID
    jobId: UUID
    buildId: UUID
    manifestHash: Sha256
    failureCode: Annotated[str, StringConstraints(min_length=1, max_length=120)]


class GraphBuildResultEvent(StrictModel):
    messageId: UUID
    messageType: Literal["GRAPH_BUILT", "OPERATION_FAILED"]
    schemaVersion: Literal[1]
    occurredAt: datetime
    producer: Literal["ai-worker"]
    correlationId: UUID
    causationId: UUID
    aggregateId: UUID
    idempotencyKey: str
    data: GraphBuildOutcome | GraphBuildFailure
