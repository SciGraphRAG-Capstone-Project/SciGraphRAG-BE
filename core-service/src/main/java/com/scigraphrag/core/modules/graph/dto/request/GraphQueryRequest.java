package com.scigraphrag.core.modules.graph.dto.request;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

public record GraphQueryRequest(
        @NotNull QueryType queryType,
        @Size(max = 2000) String text,
        @Size(max = 20) List<UUID> entityIds,
        @Size(max = 50) List<@Size(max = 100) String> entityTypes,
        @Size(max = 50) List<@Size(max = 100) String> relationTypes,
        @Min(1) @Max(5) Integer maxDepth,
        @Min(1) @Max(500) Integer maxNodes) {
    public enum QueryType {
        SEARCH,
        NEIGHBORHOOD,
        SHORTEST_PATH_PREVIEW
    }
}
