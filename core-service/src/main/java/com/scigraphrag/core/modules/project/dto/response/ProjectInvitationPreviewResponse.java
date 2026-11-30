package com.scigraphrag.core.modules.project.dto.response;

import com.scigraphrag.core.modules.project.enums.InvitationStatus;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import java.time.Instant;
import java.util.UUID;

public record ProjectInvitationPreviewResponse(
        UUID projectId,
        String projectName,
        ProjectRole role,
        InvitationStatus status,
        Instant expiresAt) {}
