package com.scigraphrag.core.modules.project.dto.request;

import jakarta.validation.constraints.*;
import java.util.List;
import java.util.UUID;

public record CreateProjectRequest(
        @NotBlank @Size(min = 3, max = 150) String name,
        @Size(max = 2000) String description,
        @NotNull UUID researchDomainId,
        @NotBlank @Size(min = 3, max = 300) String topicName,
        @NotBlank @Size(min = 20, max = 5000) String scopeDescription,
        @NotEmpty @Size(max = 50) List<@NotBlank @Size(max = 1000) String> inclusionCriteria,
        @NotEmpty @Size(max = 50) List<@NotBlank @Size(max = 1000) String> exclusionCriteria,
        @NotEmpty @Size(max = 100) List<@NotBlank @Size(max = 100) String> keywords) {}
