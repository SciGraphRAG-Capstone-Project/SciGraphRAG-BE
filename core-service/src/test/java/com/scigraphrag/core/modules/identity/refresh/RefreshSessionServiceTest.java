package com.scigraphrag.core.modules.identity.refresh;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RefreshSessionServiceTest {

    @Test
    void rotatesAndRevokesFamilyWhenOldCredentialIsReused() {
        Instant now = Instant.parse("2026-10-18T00:00:00Z");
        RefreshTokenService tokenService =
                new RefreshTokenService("test-pepper", Duration.ofDays(14), true);
        RefreshSessionService sessions =
                new RefreshSessionService(tokenService, Clock.fixed(now, ZoneOffset.UTC));
        RefreshTokenService.IssuedRefreshToken first = sessions.start(UUID.randomUUID(), now);
        RefreshTokenService.IssuedRefreshToken second = sessions.rotate(first.rawValue(), now);

        assertThatThrownBy(() -> sessions.rotate(first.rawValue(), now))
                .isInstanceOf(RefreshSessionService.InvalidRefreshTokenException.class);
        assertThatThrownBy(() -> sessions.rotate(second.rawValue(), now))
                .isInstanceOf(RefreshSessionService.InvalidRefreshTokenException.class);
    }

    @Test
    void rejectsUnknownAndExpiredCredentialsAndSupportsLogout() {
        Instant now = Instant.parse("2026-10-18T00:00:00Z");
        RefreshTokenService tokenService =
                new RefreshTokenService("pepper", Duration.ofDays(1), true);
        RefreshSessionService sessions =
                new RefreshSessionService(tokenService, Clock.fixed(now, ZoneOffset.UTC));
        assertThatThrownBy(() -> sessions.rotate("unknown", now))
                .isInstanceOf(RefreshSessionService.InvalidRefreshTokenException.class);
        RefreshTokenService.IssuedRefreshToken token = sessions.start(UUID.randomUUID(), now);
        sessions.logout(token.rawValue());
        assertThatThrownBy(() -> sessions.rotate(token.rawValue(), now))
                .isInstanceOf(RefreshSessionService.InvalidRefreshTokenException.class);
    }
}
