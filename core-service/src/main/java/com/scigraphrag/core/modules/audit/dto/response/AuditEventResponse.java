package com.scigraphrag.core.modules.audit.dto.response;

import java.time.Instant;
import java.util.UUID;

public record AuditEventResponse(
        UUID id,
        UUID actorUserId,
        UUID actorMemberId,
        UUID projectId,
        String action,
        String targetType,
        UUID targetId,
        String reason,
        Instant createdAt) {}
