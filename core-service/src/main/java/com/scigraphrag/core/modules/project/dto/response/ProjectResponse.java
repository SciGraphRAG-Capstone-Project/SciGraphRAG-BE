package com.scigraphrag.core.modules.project.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.scigraphrag.core.modules.project.enums.ProjectStatus;
import java.time.Instant;
import java.util.UUID;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ProjectResponse(
        UUID id,
        String name,
        String description,
        ProjectStatus status,
        UUID researchDomainId,
        ProjectMembershipResponse currentMembership,
        Instant deletedAt,
        Instant purgeAfter,
        Instant createdAt,
        Instant updatedAt) {}
