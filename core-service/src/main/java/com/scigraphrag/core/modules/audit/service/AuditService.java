package com.scigraphrag.core.modules.audit.service;

import java.util.UUID;

public interface AuditService {
    void record(
            UUID actorUserId,
            UUID actorMemberId,
            UUID projectId,
            String action,
            String targetType,
            UUID targetId,
            String reason);
}
