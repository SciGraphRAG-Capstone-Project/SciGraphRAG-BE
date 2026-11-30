package com.scigraphrag.core.modules.graph.dto.request;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record UpdateChatSessionRequest(
        @Size(min = 1, max = 300) String title,
        @Pattern(regexp = "ACTIVE|ARCHIVED") String status) {}
