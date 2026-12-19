package com.scigraphrag.core.modules.graph.dto.request;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

public record CreateGraphBuildRequest(
        @NotEmpty List<UUID> paperIds,
        @NotNull @Pattern(regexp = "BUILD|REBUILD") String buildMode,
        @Size(max = 255) String pipelineConfigId,
        UUID reuseArtifactFromBuildId) {
    public CreateGraphBuildRequest(List<UUID> paperIds, String buildMode, String pipelineConfigId) {
        this(paperIds, buildMode, pipelineConfigId, null);
    }
}
