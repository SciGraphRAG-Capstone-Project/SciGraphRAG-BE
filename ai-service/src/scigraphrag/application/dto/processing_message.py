"""Versioned neutral JSON contract for paper-processing commands and outcomes."""

from datetime import datetime
from enum import StrEnum
from typing import Annotated, Literal
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field, StringConstraints, model_validator

Sha256 = Annotated[str, StringConstraints(pattern=r"^[0-9a-f]{64}$")]
SafeKey = Annotated[str, StringConstraints(min_length=1, max_length=1024)]


class MessageType(StrEnum):
    PROCESS_PAPER = "PROCESS_PAPER"
    REPROCESS_PAPER = "REPROCESS_PAPER"


class ObjectReference(BaseModel):
    model_config = ConfigDict(extra="forbid", frozen=True)

    key: SafeKey
    sha256: Sha256
    contentType: Literal["application/pdf", "application/json"]
    sizeBytes: Annotated[int, Field(gt=0)]


class ParseLimitsDto(BaseModel):
    model_config = ConfigDict(extra="forbid", frozen=True)

    maxFileSizeBytes: Annotated[int, Field(gt=0)]
    maxPages: Annotated[int, Field(gt=0)]
    timeoutSeconds: Annotated[float, Field(gt=0)]


class ChunkingDto(BaseModel):
    model_config = ConfigDict(extra="forbid", frozen=True)

    maxCharacters: Annotated[int, Field(gt=0)]
    sourceLanguage: Annotated[str, StringConstraints(min_length=2, max_length=35)] = "und"


class ProcessPaperData(BaseModel):
    model_config = ConfigDict(extra="forbid", frozen=True)

    projectId: UUID
    jobId: UUID
    paperId: UUID
    sourceId: UUID
    processingRunId: UUID
    configurationId: Annotated[str, StringConstraints(min_length=1, max_length=255)]
    sourceObject: ObjectReference
    parseLimits: ParseLimitsDto
    chunking: ChunkingDto
    previousProcessingRunId: UUID | None = None


class ProcessingCommand(BaseModel):
    model_config = ConfigDict(extra="forbid", frozen=True)

    messageId: UUID
    messageType: MessageType
    schemaVersion: Literal[1]
    occurredAt: datetime
    producer: Literal["core-platform-service"]
    correlationId: UUID
    causationId: UUID | None
    aggregateId: UUID
    idempotencyKey: Annotated[str, StringConstraints(min_length=1, max_length=255)]
    data: ProcessPaperData

    @model_validator(mode="after")
    def validate_lineage(self) -> "ProcessingCommand":
        if self.aggregateId != self.data.processingRunId:
            raise ValueError("aggregateId must equal data.processingRunId")
        is_reprocess = self.messageType is MessageType.REPROCESS_PAPER
        if is_reprocess != (self.data.previousProcessingRunId is not None):
            raise ValueError("previousProcessingRunId is required only for REPROCESS_PAPER")
        return self


class ProcessingOutcome(BaseModel):
    model_config = ConfigDict(extra="forbid", frozen=True)

    projectId: UUID
    jobId: UUID
    paperId: UUID
    sourceId: UUID
    processingRunId: UUID
    parseArtifact: ObjectReference
    chunkArtifact: ObjectReference
    sourceSha256: Sha256
    parseArtifactSha256: Sha256
    chunkArtifactSha256: Sha256
    conversionStatus: str
    issueCodes: tuple[str, ...]
