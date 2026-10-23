package com.scigraphrag.core.modules.project.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.scigraphrag.core.modules.project.enums.MemberStatus;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ProjectMembershipResponse(
        UUID id,
        UUID projectId,
        UUID userId,
        String userDisplayName,
        String userEmail,
        ProjectRole role,
        MemberStatus status,
        List<String> effectivePermissions,
        List<PermissionOverrideResponse> permissionOverrides,
        Instant joinedAt,
        Instant removedAt) {}
