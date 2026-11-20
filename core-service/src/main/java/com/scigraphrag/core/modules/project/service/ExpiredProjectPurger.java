package com.scigraphrag.core.modules.project.service;

import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.project.entity.ProjectEntity;
import com.scigraphrag.core.modules.project.enums.ProjectStatus;
import com.scigraphrag.core.modules.project.repository.ProjectJpaRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ExpiredProjectPurger {
    private final ProjectJpaRepository projects;
    private final AuditService audit;
    private final Clock clock;

    @Transactional
    public void purgeIfExpired(UUID projectId) {
        ProjectEntity project = projects.findForUpdate(projectId).orElse(null);
        if (project == null) return;
        Instant now = clock.instant();
        if (project.getStatus() != ProjectStatus.RECYCLE_BIN
                || project.getPurgeAfter() == null
                || project.getPurgeAfter().isAfter(now)) return;
        project.markPurged(now);
        audit.record(null, null, projectId, "PROJECT_AUTO_PURGED", "PROJECT", projectId, null);
    }
}
