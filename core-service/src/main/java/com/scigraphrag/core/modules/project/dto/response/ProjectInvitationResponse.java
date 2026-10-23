package com.scigraphrag.core.modules.project.dto.response;

import com.scigraphrag.core.modules.project.enums.InvitationStatus;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record ProjectInvitationResponse(
        UUID id,
        UUID projectId,
        String email,
        ProjectRole role,
        InvitationStatus status,
        List<PermissionOverrideInputResponse> requestedPermissionOverrides,
        Instant expiresAt,
        Instant createdAt) {}
