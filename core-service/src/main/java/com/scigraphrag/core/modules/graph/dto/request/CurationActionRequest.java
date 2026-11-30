package com.scigraphrag.core.modules.graph.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

public record CurationActionRequest(
        @NotNull ActionType actionType,
        @NotNull UUID targetId,
        UUID mergeTargetEntityId,
        @NotBlank @Size(max = 5000) String reason,
        @Valid ActionContext context) {
    public CurationActionRequest(
            ActionType actionType, UUID targetId, UUID mergeTargetEntityId, String reason) {
        this(actionType, targetId, mergeTargetEntityId, reason, null);
    }

    public enum ActionType {
        MERGE_EXISTING_ENTITIES,
        DELETE_EXISTING_ENTITY,
        DELETE_EXISTING_RELATION,
        ACCEPT_EXISTING_ASSERTION,
        WITHDRAW_ACCEPTED_ASSERTION
    }

    public record ActionContext(
            @Size(max = 500) String entityName,
            @Size(max = 500) String mergeTargetEntityName,
            @Size(max = 500) String relationName,
            @Size(max = 2000) String assertion,
            @Valid @Size(max = 20) List<EvidenceSnapshot> evidence) {}

    public record EvidenceSnapshot(
            @Size(max = 500) String paperTitle,
            @Size(max = 10000) String text,
            Integer page,
            @Size(max = 500) String section) {}
}
