package com.scigraphrag.core.modules.project.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.project.entity.ProjectEntity;
import com.scigraphrag.core.modules.project.enums.ProjectStatus;
import com.scigraphrag.core.modules.project.repository.ProjectJpaRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ExpiredProjectPurgerTest {
    private final Instant now = Instant.parse("2026-11-19T00:00:00Z");
    private final ProjectJpaRepository projects = mock(ProjectJpaRepository.class);
    private final AuditService audit = mock(AuditService.class);
    private final ExpiredProjectPurger purger =
            new ExpiredProjectPurger(projects, audit, Clock.fixed(now, ZoneOffset.UTC));

    @Test
    void purgesOnlyExpiredRecycledProjectAndAuditsOnce() {
        UUID id = UUID.randomUUID();
        ProjectEntity project =
                ProjectEntity.create(
                        id, "Research", null, UUID.randomUUID(), now.minusSeconds(31L * 24 * 3600));
        project.moveToRecycleBin(now.minusSeconds(31L * 24 * 3600));
        when(projects.findForUpdate(id)).thenReturn(Optional.of(project));
        purger.purgeIfExpired(id);
        purger.purgeIfExpired(id);
        assertThat(project.getStatus()).isEqualTo(ProjectStatus.PURGED);
        verify(audit, times(1)).record(null, null, id, "PROJECT_AUTO_PURGED", "PROJECT", id, null);
    }

    @Test
    void restoredOrNotYetExpiredProjectIsUntouched() {
        UUID id = UUID.randomUUID();
        ProjectEntity project = ProjectEntity.create(id, "Research", null, UUID.randomUUID(), now);
        project.moveToRecycleBin(now);
        when(projects.findForUpdate(id)).thenReturn(Optional.of(project));
        purger.purgeIfExpired(id);
        assertThat(project.getStatus()).isEqualTo(ProjectStatus.RECYCLE_BIN);
        project.restore(now);
        purger.purgeIfExpired(id);
        assertThat(project.getStatus()).isEqualTo(ProjectStatus.DRAFT);
        verifyNoInteractions(audit);
    }

    @Test
    void missingProjectIsIgnored() {
        UUID id = UUID.randomUUID();
        when(projects.findForUpdate(id)).thenReturn(Optional.empty());
        purger.purgeIfExpired(id);
        verifyNoInteractions(audit);
    }
}
