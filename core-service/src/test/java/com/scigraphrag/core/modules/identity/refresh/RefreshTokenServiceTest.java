package com.scigraphrag.core.modules.identity.refresh;

import static com.scigraphrag.core.support.SecurityTestProperties.authPolicy;
import static com.scigraphrag.core.support.SecurityTestProperties.security;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class RefreshTokenServiceTest {

    @Test
    void generatesHighEntropyOpaqueCredentialAndOnlyDigestForPersistence() {
        RefreshTokenService service = new RefreshTokenService(security(), authPolicy());
        RefreshTokenService.IssuedRefreshToken issued =
                service.issue(Instant.parse("2026-10-18T00:00:00Z"));

        assertThat(issued.rawValue()).hasSizeGreaterThanOrEqualTo(43);
        assertThat(issued.digest()).doesNotContain(issued.rawValue());
        assertThat(service.matches(issued.rawValue(), issued.digest())).isTrue();
        assertThat(service.matches(issued.rawValue() + "x", issued.digest())).isFalse();
    }

    @Test
    void rejectsInvalidRawDigestInputs() {
        RefreshTokenService service =
                new RefreshTokenService(security(), authPolicy(Duration.ofDays(1), false));
        assertThatThrownBy(() -> service.digest(null)).isInstanceOf(IllegalArgumentException.class);
        assertThat(service.matches(null, "digest")).isFalse();
    }
}
