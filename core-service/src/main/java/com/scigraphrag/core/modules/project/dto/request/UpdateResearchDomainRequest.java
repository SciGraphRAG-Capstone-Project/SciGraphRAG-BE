package com.scigraphrag.core.modules.project.dto.request;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;

public record UpdateResearchDomainRequest(
        UUID parentId,
        @NotBlank @Size(max = 100) String code,
        @NotBlank @Size(max = 200) String name,
        @Size(max = 2000) String description,
        @Max(1_000_000) int displayOrder) {}
