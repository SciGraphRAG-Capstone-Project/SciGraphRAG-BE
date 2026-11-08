package com.scigraphrag.core.modules.identity.jwt;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;

class AccessTokenIssuerTest {

    @Test
    void emitsShortLivedMinimumClaimsWithoutMutableAuthorizationData() {
        JwtEncoder encoder = mock(JwtEncoder.class);
        when(encoder.encode(any(JwtEncoderParameters.class))).thenReturn(jwt());
        AccessTokenIssuer issuer =
                new AccessTokenIssuer(
                        encoder,
                        "https://api.example.test",
                        "scigraph",
                        Clock.fixed(Instant.parse("2026-10-18T00:00:00Z"), ZoneOffset.UTC),
                        Duration.ofMinutes(10));

        AccessTokenIssuer.IssuedAccessToken result =
                issuer.issue(UUID.randomUUID(), "RESEARCHER", 7);

        assertThat(result.value()).isEqualTo("signed-access-token");
        assertThat(result.expiresInSeconds()).isEqualTo(600);
    }

    @Test
    void rejectsNonShortLifetime() {
        JwtEncoder encoder = mock(JwtEncoder.class);
        Clock clock = Clock.fixed(Instant.parse("2026-10-18T00:00:00Z"), ZoneOffset.UTC);
        assertThatThrownBy(
                        () ->
                                new AccessTokenIssuer(
                                        encoder, "issuer", "audience", clock, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () ->
                                new AccessTokenIssuer(
                                        encoder,
                                        "issuer",
                                        "audience",
                                        clock,
                                        Duration.ofMinutes(16)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static Jwt jwt() {
        Instant now = Instant.parse("2026-10-18T00:00:00Z");
        return Jwt.withTokenValue("signed-access-token")
                .header("alg", "RS256")
                .subject("user")
                .issuedAt(now)
                .expiresAt(now.plusSeconds(600))
                .build();
    }
}
