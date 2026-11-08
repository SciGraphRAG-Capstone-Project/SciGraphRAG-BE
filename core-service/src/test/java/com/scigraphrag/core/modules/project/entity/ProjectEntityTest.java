package com.scigraphrag.core.modules.project.entity;

import static org.assertj.core.api.Assertions.assertThat;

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
    void updatesMetadataWithoutChangingDomainAndCanArchive() {
        Instant now = Instant.parse("2026-11-08T00:00:00Z");
        ProjectEntity project =
                ProjectEntity.create(UUID.randomUUID(), "Before", "Old", UUID.randomUUID(), now);

        project.updateSettings("After", "New", UUID.randomUUID(), false, now.plusSeconds(1));
        project.archive(now.plusSeconds(2));

        assertThat(project.getName()).isEqualTo("After");
        assertThat(project.getDescription()).isEqualTo("New");
        assertThat(project.getResearchDomainId()).isNull();
        assertThat(project.getStatus()).isEqualTo(ProjectStatus.ARCHIVED);
        assertThat(project.getUpdatedAt()).isEqualTo(now.plusSeconds(2));
    }
}
