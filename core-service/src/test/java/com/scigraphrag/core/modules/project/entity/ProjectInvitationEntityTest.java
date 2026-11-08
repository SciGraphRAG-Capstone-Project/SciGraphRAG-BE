package com.scigraphrag.core.modules.project.entity;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.modules.project.enums.InvitationStatus;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ProjectInvitationEntityTest {
    @Test
    void supportsUnregisteredInviteeAndCanonicalTerminalStatuses() {
        Instant now = Instant.parse("2026-11-08T00:00:00Z");
        ProjectInvitationEntity invitation =
                ProjectInvitationEntity.create(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        null,
                        UUID.randomUUID(),
                        "new.user@example.org",
                        ProjectRole.RESEARCHER,
                        new ObjectMapper().createArrayNode(),
                        "hash",
                        now.plusSeconds(604800),
                        now);

        assertThat(invitation.getInviteeUserId()).isNull();
        invitation.bindInvitee(UUID.randomUUID());
        invitation.decline();
        assertThat(invitation.getStatus()).isEqualTo(InvitationStatus.DECLINED);

        ProjectInvitationEntity revoked =
                ProjectInvitationEntity.create(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        null,
                        UUID.randomUUID(),
                        "other@example.org",
                        ProjectRole.CURATOR,
                        new ObjectMapper().createArrayNode(),
                        "other-hash",
                        now.plusSeconds(604800),
                        now);
        revoked.revoke();
        assertThat(revoked.getStatus()).isEqualTo(InvitationStatus.REVOKED);
    }
}
