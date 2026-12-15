"""Strict neutral DTOs for the Core-to-AI graph boundary."""

from datetime import datetime
from enum import StrEnum
from typing import Annotated, Any, Literal
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field, StringConstraints, model_validator

JsonObject = dict[str, Any]
IdempotencyKey = Annotated[str, StringConstraints(min_length=8, max_length=128)]


class StrictDto(BaseModel):
    model_config = ConfigDict(extra="forbid", frozen=True)


class GraphQueryType(StrEnum):
    SEARCH = "SEARCH"
    NEIGHBORHOOD = "NEIGHBORHOOD"
    SHORTEST_PATH_PREVIEW = "SHORTEST_PATH_PREVIEW"


class TargetType(StrEnum):
    ENTITY = "ENTITY"
    ASSERTION = "ASSERTION"
    RELATION = "RELATION"
    EVIDENCE_UNIT = "EVIDENCE_UNIT"


class AssertionStatus(StrEnum):
    ACCEPTED = "ACCEPTED"
    NEEDS_REVIEW = "NEEDS_REVIEW"


class CurationActionType(StrEnum):
    MERGE_EXISTING_ENTITIES = "MERGE_EXISTING_ENTITIES"
    DELETE_EXISTING_ENTITY = "DELETE_EXISTING_ENTITY"
    DELETE_EXISTING_RELATION = "DELETE_EXISTING_RELATION"
    ACCEPT_EXISTING_ASSERTION = "ACCEPT_EXISTING_ASSERTION"
    WITHDRAW_ACCEPTED_ASSERTION = "WITHDRAW_ACCEPTED_ASSERTION"


class ScopedRequest(StrictDto):
    correlationId: UUID
    projectId: UUID
    requestedByUserId: UUID
    requestedByMemberId: UUID
    buildId: UUID


class GraphQueryRequest(ScopedRequest):
    queryType: GraphQueryType
    text: Annotated[str, StringConstraints(max_length=2000)] | None = None
    entityIds: Annotated[tuple[UUID, ...], Field(max_length=20)] = ()
    entityTypes: Annotated[tuple[str, ...], Field(max_length=50)] = ()
    relationTypes: Annotated[tuple[str, ...], Field(max_length=50)] = ()
    maxDepth: Annotated[int, Field(ge=1, le=5)] = 2
    maxNodes: Annotated[int, Field(ge=1, le=500)] = 100
    offset: Annotated[int, Field(ge=0)] = 0

    @model_validator(mode="after")
    def validate_query_shape(self) -> "GraphQueryRequest":
        if self.offset and (
            self.queryType is not GraphQueryType.SEARCH
            or self.text
            or self.entityIds
            or self.entityTypes
            or self.relationTypes
            or self.maxDepth != 1
        ):
            raise ValueError("offset is only supported for the full graph overview")
        if self.queryType is not GraphQueryType.SEARCH and not self.entityIds:
            raise ValueError(f"{self.queryType} requires entityIds")
        if len(set(self.entityIds)) != len(self.entityIds):
            raise ValueError("entityIds must be unique")
        return self


class EvidenceRequest(ScopedRequest):
    targetType: TargetType
    targetId: UUID


class QaRequest(ScopedRequest):
    resultId: UUID
    idempotencyKey: IdempotencyKey
    question: Annotated[str, StringConstraints(min_length=3, max_length=5000)]
    retrievalPreference: Literal["AUTO"] = "AUTO"
    maxEvidenceItems: Annotated[int, Field(ge=1, le=100)] = 20
    conversationEvidence: list[JsonObject] = Field(default_factory=list, max_length=100)
    mode: Literal["GRAPH", "PROJECT"] = "GRAPH"
    projectContext: JsonObject = Field(default_factory=dict)


class HiddenPathRequest(ScopedRequest):
    resultId: UUID
    idempotencyKey: IdempotencyKey
    sourceEntityId: UUID
    targetEntityId: UUID
    maxHops: Annotated[int, Field(ge=1)]
    cursor: Annotated[str, StringConstraints(min_length=2, max_length=1000)] | None = None
    maxPaths: Annotated[int, Field(ge=1)]

    @model_validator(mode="after")
    def validate_endpoints(self) -> "HiddenPathRequest":
        if self.sourceEntityId == self.targetEntityId:
            raise ValueError("sourceEntityId and targetEntityId must differ")
        return self


class HiddenPathOverviewRequest(ScopedRequest):
    resultId: UUID
    idempotencyKey: IdempotencyKey
    maxHops: Annotated[int, Field(ge=1)]
    cursor: Annotated[str, StringConstraints(min_length=2, max_length=1000)] | None = None
    maxPaths: Annotated[int, Field(ge=1)]


class AssertionSearchRequest(ScopedRequest):
    status: AssertionStatus | None = None
    query: Annotated[str, StringConstraints(max_length=500)] | None = None
    page: Annotated[int, Field(ge=0)]
    size: Annotated[int, Field(ge=1, le=100)]


class CurationRequest(ScopedRequest):
    actionId: UUID
    idempotencyKey: IdempotencyKey
    actionType: CurationActionType
    targetId: UUID
    mergeTargetEntityId: UUID | None = None
    reason: Annotated[str, StringConstraints(min_length=1, max_length=5000)]

    @model_validator(mode="after")
    def validate_merge_target(self) -> "CurationRequest":
        needs_target = self.actionType is CurationActionType.MERGE_EXISTING_ENTITIES
        if needs_target != (self.mergeTargetEntityId is not None):
            raise ValueError("mergeTargetEntityId is required only for MERGE_EXISTING_ENTITIES")
        if self.mergeTargetEntityId == self.targetId:
            raise ValueError("merge target must differ from source target")
        return self


class FindingValidityRequest(StrictDto):
    correlationId: UUID
    findingId: UUID
    projectId: UUID
    buildId: UUID
    snapshotHash: Annotated[str, StringConstraints(pattern=r"^[a-f0-9]{64}$")]
    assertionIds: tuple[UUID, ...] = ()
    evidenceUnitIds: tuple[UUID, ...] = ()


class FindingValidityResult(StrictDto):
    findingId: UUID
    currentValidity: Literal["STILL_SUPPORTED", "NO_LONGER_SUPPORTED", "UNABLE_TO_VERIFY"]
    checkedAt: datetime
    checkError: Annotated[str, StringConstraints(max_length=500)] | None = None


class SuccessEnvelope(StrictDto):
    code: Literal[200] = 200
    message: str
    data: JsonObject
