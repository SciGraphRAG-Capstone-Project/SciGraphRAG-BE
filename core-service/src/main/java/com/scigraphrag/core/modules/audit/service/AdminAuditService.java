package com.scigraphrag.core.modules.audit.service;

import com.scigraphrag.core.modules.audit.dto.response.AuditEventPageResponse;
import java.util.UUID;

public interface AdminAuditService {
    AuditEventPageResponse list(
            UUID actorUserId, int page, int size, String action, String targetType, UUID targetId);
}
