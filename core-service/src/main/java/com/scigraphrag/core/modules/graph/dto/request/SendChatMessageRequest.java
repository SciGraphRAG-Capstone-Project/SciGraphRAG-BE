package com.scigraphrag.core.modules.graph.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record SendChatMessageRequest(
        @NotBlank @Size(min = 3, max = 5000) String content,
        @Pattern(regexp = "PROJECT|GRAPH") String mode) {
    public String effectiveMode() {
        return mode == null ? "GRAPH" : mode;
    }
}
