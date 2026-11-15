package com.scigraphrag.core.modules.identity.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import com.scigraphrag.core.modules.identity.service.AuthApplicationService;
import com.scigraphrag.core.modules.identity.service.UserAdministrationService;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

class AuthMapperTest {
    private final AuthMapper mapper = Mappers.getMapper(AuthMapper.class);

    @Test
    void mapsCompleteSessionContract() {
        Instant now = Instant.parse("2026-10-20T00:00:00Z");
        UUID id = UUID.randomUUID();
        var user =
                new AuthApplicationService.AuthenticatedUser(
                        id, "a@example.com", "A", "RESEARCHER", "ACTIVE", 0, now, now);
        var session =
                new AuthApplicationService.Session(
                        "access", 600, "raw", now.plusSeconds(1200), user);

        var response = mapper.toTokenResponse(session);

        assertThat(response.tokenType()).isEqualTo("Bearer");
        assertThat(response.accessToken()).isEqualTo("access");
        assertThat(response.expiresInSeconds()).isEqualTo(600);
        assertThat(response.refreshExpiresAt()).isEqualTo(now.plusSeconds(1200));
        assertThat(response.user().id()).isEqualTo(id);
        assertThat(response.user().systemRole()).isEqualTo("RESEARCHER");
    }

    @Test
    void mapsNullInputsAsNull() {
        assertThat(mapper.toTokenResponse(null)).isNull();
        assertThat(mapper.toUserResponse(null)).isNull();
        assertThat(mapper.toUserPageResponse(null)).isNull();
    }

    @Test
    void mapsAdminUserPageContract() {
        Instant now = Instant.parse("2026-11-10T00:00:00Z");
        UUID id = UUID.randomUUID();
        var user =
                new AuthApplicationService.AuthenticatedUser(
                        id, "admin@example.com", "Admin", "ADMIN", "ACTIVE", 0, now, now);
        var page =
                new UserAdministrationService.UserPage(
                        List.of(user),
                        new UserAdministrationService.PageView(0, 20, 1, 1, true, true));

        var response = mapper.toUserPageResponse(page);

        assertThat(response.items())
                .singleElement()
                .satisfies(
                        item -> {
                            assertThat(item.id()).isEqualTo(id);
                            assertThat(item.systemRole()).isEqualTo("ADMIN");
                        });
        assertThat(response.page().totalElements()).isEqualTo(1);
        assertThat(response.page().first()).isTrue();
        assertThat(response.page().last()).isTrue();
    }

    @Test
    void mapsOtpChallengeAndPublicPurpose() {
        UUID challengeId = UUID.randomUUID();
        Instant expiresAt = Instant.parse("2026-10-20T00:05:00Z");
        Instant resendAvailableAt = Instant.parse("2026-10-20T00:01:00Z");
        var challenge =
                new AuthApplicationService.OtpChallenge(
                        challengeId, "a***@example.com", "REGISTER", expiresAt, resendAvailableAt);

        var response = mapper.toOtpChallengeResponse(challenge);

        assertThat(response.challengeId()).isEqualTo(challengeId);
        assertThat(response.emailMasked()).isEqualTo("a***@example.com");
        assertThat(response.purpose()).isEqualTo("REGISTER");
        assertThat(response.expiresAt()).isEqualTo(expiresAt);
        assertThat(response.resendAvailableAt()).isEqualTo(resendAvailableAt);
    }
}
