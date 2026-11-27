package com.scigraphrag.core.modules.graph.dto.request;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record GraphQaRequest(
        @NotBlank @Size(min = 3, max = 5000) String question,
        RetrievalPreference retrievalPreference,
        @Min(1) @Max(100) Integer maxEvidenceItems) {
    public enum RetrievalPreference {
        AUTO
    }
}
