package com.scigraphrag.core.modules.identity.refresh;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class RefreshTokenServiceTest {

    @Test
    void generatesHighEntropyOpaqueCookieAndOnlyDigestForPersistence() {
        RefreshTokenService service =
                new RefreshTokenService("test-pepper", Duration.ofDays(14), true);
        RefreshTokenService.IssuedRefreshToken issued =
                service.issue(Instant.parse("2026-10-18T00:00:00Z"));

        assertThat(issued.rawValue()).hasSizeGreaterThanOrEqualTo(43);
        assertThat(issued.digest()).doesNotContain(issued.rawValue());
        assertThat(service.matches(issued.rawValue(), issued.digest())).isTrue();
        assertThat(service.matches(issued.rawValue() + "x", issued.digest())).isFalse();
        assertThat(issued.cookie().isHttpOnly()).isTrue();
        assertThat(issued.cookie().isSecure()).isTrue();
        assertThat(issued.cookie().getSameSite()).isEqualTo("Strict");
        assertThat(issued.cookie().getPath()).isEqualTo("/api/v1/auth");
        assertThat(issued.cookie().getDomain()).isNull();
    }

    @Test
    void rejectsInvalidConfigurationAndRawDigestInputsAndCanClearCookie() {
        assertThatThrownBy(() -> new RefreshTokenService("", Duration.ofDays(1), true))
                .isInstanceOf(IllegalArgumentException.class);
        RefreshTokenService service = new RefreshTokenService("pepper", Duration.ofDays(1), false);
        assertThatThrownBy(() -> service.digest(null)).isInstanceOf(IllegalArgumentException.class);
        assertThat(service.matches(null, "digest")).isFalse();
        assertThat(service.clearCookie().getMaxAge().isZero()).isTrue();
    }
}
