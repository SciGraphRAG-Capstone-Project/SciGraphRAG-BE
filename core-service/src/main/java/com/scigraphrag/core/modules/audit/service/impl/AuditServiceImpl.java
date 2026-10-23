package com.scigraphrag.core.modules.audit.service.impl;

import com.scigraphrag.core.modules.audit.entity.AuditEventEntity;
import com.scigraphrag.core.modules.audit.repository.AuditEventJpaRepository;
import com.scigraphrag.core.modules.audit.service.AuditService;
import java.time.Clock;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class AuditServiceImpl implements AuditService {
    private final AuditEventJpaRepository repository;
    private final Clock clock;

    @Override
    public void record(
            UUID actorUserId,
            UUID actorMemberId,
            UUID projectId,
            String action,
            String targetType,
            UUID targetId,
            String reason) {
        repository.save(
                AuditEventEntity.create(
                        actorUserId,
                        actorMemberId,
                        projectId,
                        action,
                        targetType,
                        targetId,
                        reason,
                        clock.instant()));
    }
}
