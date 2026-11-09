package com.scigraphrag.core.modules.project.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scigraphrag.core.modules.project.enums.ProjectStatus;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ProjectEntityTest {
    @Test
    void createsDraftAndStoresOptionalDomainWithoutTopicProfile() {
        Instant now = Instant.parse("2026-11-08T00:00:00Z");
        UUID domainId = UUID.randomUUID();
        ProjectEntity project =
                ProjectEntity.create(UUID.randomUUID(), "Project", null, UUID.randomUUID(), now);

        assertThat(project.getStatus()).isEqualTo(ProjectStatus.DRAFT);
        assertThat(project.getResearchDomainId()).isNull();

        project.updateSettings(null, null, domainId, true, now.plusSeconds(1));
        assertThat(project.getResearchDomainId()).isEqualTo(domainId);
    }

    @Test
    void updatesMetadataWithoutChangingDomainAndRejectsDraftArchive() {
        Instant now = Instant.parse("2026-11-08T00:00:00Z");
        ProjectEntity project =
                ProjectEntity.create(UUID.randomUUID(), "Before", "Old", UUID.randomUUID(), now);

        project.updateSettings("After", "New", UUID.randomUUID(), false, now.plusSeconds(1));
        assertThatThrownBy(() -> project.archive(now.plusSeconds(2)))
                .isInstanceOf(IllegalStateException.class);

        assertThat(project.getName()).isEqualTo("After");
        assertThat(project.getDescription()).isEqualTo("New");
        assertThat(project.getResearchDomainId()).isNull();
        assertThat(project.getStatus()).isEqualTo(ProjectStatus.DRAFT);
        assertThat(project.getUpdatedAt()).isEqualTo(now.plusSeconds(1));
    }

    @Test
    void recordsRecycleWindowAndAcceptsEarlyPermanentDeleteAsPurgedMarker() {
        Instant now = Instant.parse("2026-11-08T00:00:00Z");
        ProjectEntity project =
                ProjectEntity.create(UUID.randomUUID(), "Project", null, UUID.randomUUID(), now);

        project.moveToRecycleBin(now.plusSeconds(1));

        assertThat(project.getStatus()).isEqualTo(ProjectStatus.RECYCLE_BIN);
        assertThat(project.getPreDeleteStatus()).isEqualTo(ProjectStatus.DRAFT);
        assertThat(project.getDeletedAt()).isEqualTo(now.plusSeconds(1));
        assertThat(project.getPurgeAfter()).isEqualTo(now.plusSeconds(1).plusSeconds(2_592_000));

        project.markPurged(now.plusSeconds(2));
        assertThat(project.getStatus()).isEqualTo(ProjectStatus.PURGED);
        assertThatThrownBy(() -> project.moveToRecycleBin(now.plusSeconds(3)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> project.markPurged(now.plusSeconds(3)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> project.unarchive(now.plusSeconds(3)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void activatesWithDomainAndRestoresRecordedDraftOrArchivedStateBeforeDeadline() {
        Instant now = Instant.parse("2026-11-08T00:00:00Z");
        ProjectEntity draft =
                ProjectEntity.create(UUID.randomUUID(), "Draft", null, UUID.randomUUID(), now);
        draft.moveToRecycleBin(now);
        draft.restore(now.plusSeconds(1));
        assertThat(draft.getStatus()).isEqualTo(ProjectStatus.DRAFT);
        assertThat(draft.getDeletedAt()).isNull();
        assertThat(draft.getPreDeleteStatus()).isNull();

        ProjectEntity archived =
                ProjectEntity.create(UUID.randomUUID(), "Archived", null, UUID.randomUUID(), now);
        archived.updateSettings(null, null, UUID.randomUUID(), true, now);
        archived.activate(now);
        archived.archive(now);
        archived.moveToRecycleBin(now);
        archived.restore(now.plusSeconds(1));
        assertThat(archived.getStatus()).isEqualTo(ProjectStatus.ARCHIVED);

        ProjectEntity expired =
                ProjectEntity.create(UUID.randomUUID(), "Expired", null, UUID.randomUUID(), now);
        expired.moveToRecycleBin(now);
        assertThatThrownBy(() -> expired.restore(now.plusSeconds(30L * 24 * 60 * 60)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(expired.getStatus()).isEqualTo(ProjectStatus.RECYCLE_BIN);
    }
}
