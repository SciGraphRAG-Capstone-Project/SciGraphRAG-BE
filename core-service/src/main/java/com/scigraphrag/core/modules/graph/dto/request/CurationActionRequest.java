package com.scigraphrag.core.modules.graph.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;

public record CurationActionRequest(
        @NotNull ActionType actionType,
        @NotNull UUID targetId,
        UUID mergeTargetEntityId,
        @NotBlank @Size(max = 5000) String reason) {
    public enum ActionType {
        MERGE_EXISTING_ENTITIES,
        DELETE_EXISTING_ENTITY,
        DELETE_EXISTING_RELATION,
        ACCEPT_EXISTING_ASSERTION,
        WITHDRAW_ACCEPTED_ASSERTION
    }
}
