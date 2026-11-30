package com.scigraphrag.core.modules.graph.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record CurationDecisionRequest(@NotNull Decision decision, @Size(max = 5000) String reason) {
    public enum Decision {
        APPROVE,
        REJECT
    }
}
