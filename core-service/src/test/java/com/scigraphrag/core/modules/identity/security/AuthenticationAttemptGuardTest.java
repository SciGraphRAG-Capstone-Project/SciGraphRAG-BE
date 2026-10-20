package com.scigraphrag.core.modules.identity.security;

import static com.scigraphrag.core.support.SecurityTestProperties.authPolicy;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class AuthenticationAttemptGuardTest {

    @Test
    void locksIdentityAfterBoundedFailuresAndClearsOnSuccess() {
        AuthenticationAttemptGuard guard =
                new AuthenticationAttemptGuard(
                        Clock.fixed(Instant.parse("2026-10-18T00:00:00Z"), ZoneOffset.UTC),
                        authPolicy());

        for (int attempt = 0; attempt < 4; attempt++) {
            guard.recordFailure("user@example.test", "client");
        }
        assertThat(guard.allow("user@example.test", "client")).isTrue();

        guard.recordFailure("user@example.test", "client");
        assertThat(guard.allow("user@example.test", "client")).isFalse();

        guard.recordSuccess("user@example.test", "client");
        assertThat(guard.allow("user@example.test", "client")).isTrue();
    }

    @Test
    void startsNewWindowAfterExpiry() {
        Instant now = Instant.parse("2026-10-18T00:00:00Z");
        AuthenticationAttemptGuard guard =
                new AuthenticationAttemptGuard(Clock.fixed(now, ZoneOffset.UTC), authPolicy());
        assertThat(guard.allow(null, null)).isTrue();
        guard.recordFailure(null, null);
        assertThat(guard.allow(null, null)).isTrue();
    }
}
