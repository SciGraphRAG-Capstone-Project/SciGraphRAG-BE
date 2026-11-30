package com.scigraphrag.core.modules.graph.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.UUID;

public record SaveResearchFindingRequest(
        @NotNull ResultType resultType,
        @NotNull UUID resultReferenceId,
        @Size(max = 300) String title,
        @Positive Integer pathRank) {
    public enum ResultType {
        SCIENTIFIC_QA,
        HIDDEN_PATH
    }
}
