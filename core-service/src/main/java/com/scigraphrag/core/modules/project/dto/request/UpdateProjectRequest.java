package com.scigraphrag.core.modules.project.dto.request;

import jakarta.validation.constraints.Size;
import java.util.UUID;

public record UpdateProjectRequest(
        @Size(min = 3, max = 150) String name,
        @Size(max = 2000) String description,
        UUID researchDomainId) {}
