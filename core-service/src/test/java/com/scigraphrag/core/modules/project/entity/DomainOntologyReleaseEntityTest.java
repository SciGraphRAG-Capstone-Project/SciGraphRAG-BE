package com.scigraphrag.core.modules.project.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scigraphrag.core.modules.project.enums.OntologyReleaseStatus;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DomainOntologyReleaseEntityTest {
    private static final Instant CREATED = Instant.parse("2026-11-10T00:00:00Z");
    private static final Instant UPDATED = Instant.parse("2026-11-10T01:00:00Z");

    @Test
    void draftCanBePublishedAndCannotReturnToDraft() {
        var release = DomainOntologyReleaseEntity.draft(UUID.randomUUID(), "v1", CREATED);

        release.publish(UPDATED);

        assertThat(release.getStatus()).isEqualTo(OntologyReleaseStatus.PUBLISHED);
        assertThat(release.getPublishedAt()).isEqualTo(UPDATED);
        assertThatThrownBy(() -> release.publish(UPDATED))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> release.changeStatus(OntologyReleaseStatus.DRAFT, UPDATED))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void draftCannotBeDeactivatedAndPublishedCanBeReactivated() {
        var draft = DomainOntologyReleaseEntity.draft(UUID.randomUUID(), "v1", CREATED);
        assertThatThrownBy(() -> draft.changeStatus(OntologyReleaseStatus.INACTIVE, UPDATED))
                .isInstanceOf(IllegalStateException.class);

        draft.publish(UPDATED);
        draft.changeStatus(OntologyReleaseStatus.INACTIVE, CREATED);
        assertThat(draft.getStatus()).isEqualTo(OntologyReleaseStatus.INACTIVE);
        draft.changeStatus(OntologyReleaseStatus.PUBLISHED, UPDATED);
        assertThat(draft.getStatus()).isEqualTo(OntologyReleaseStatus.PUBLISHED);
    }

    @Test
    void sameStatusAndInactiveStatusAreHandled() {
        var release = DomainOntologyReleaseEntity.draft(UUID.randomUUID(), "v1", CREATED);

        release.changeStatus(OntologyReleaseStatus.DRAFT, UPDATED);
        assertThat(release.getStatus()).isEqualTo(OntologyReleaseStatus.DRAFT);

        release.publish(UPDATED);
        release.changeStatus(OntologyReleaseStatus.PUBLISHED, CREATED);
        assertThat(release.getStatus()).isEqualTo(OntologyReleaseStatus.PUBLISHED);
    }
}
