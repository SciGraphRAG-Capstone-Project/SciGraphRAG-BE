package com.scigraphrag.core.config.security;

import static com.scigraphrag.core.support.SecurityTestProperties.authPolicy;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class AuthPolicyPropertiesTest {

    @Test
    void acceptsBoundedOperationalPolicyAndCopiesIssuerList() {
        AuthPolicyProperties properties = authPolicy();
        assertThat(properties.accessTokenLifetime()).isEqualTo(Duration.ofMinutes(10));
        assertThat(properties.googleTrustedIssuers()).contains("https://accounts.google.com");
    }

    @Test
    void rejectsUnsafeDurations() {
        assertThatThrownBy(() -> properties(Duration.ZERO, Duration.ofDays(1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("access-token-lifetime");
        assertThatThrownBy(() -> properties(Duration.ofMinutes(16), Duration.ofDays(1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("15 minutes");
        assertThatThrownBy(() -> properties(Duration.ofMinutes(10), Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("refresh-token-lifetime");
    }

    private static AuthPolicyProperties properties(Duration access, Duration refresh) {
        return new AuthPolicyProperties(
                access,
                refresh,
                32,
                "refresh",
                "/api/v1/auth",
                "Strict",
                true,
                Duration.ofMinutes(10),
                Duration.ofMinutes(1),
                5,
                5,
                100,
                Duration.ofMinutes(15),
                Duration.ofMinutes(15),
                List.of("https://accounts.google.com"),
                3600);
    }
}
