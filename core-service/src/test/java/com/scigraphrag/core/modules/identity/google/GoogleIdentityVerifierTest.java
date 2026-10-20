package com.scigraphrag.core.modules.identity.google;

import static com.scigraphrag.core.support.SecurityTestProperties.authPolicy;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;

class GoogleIdentityVerifierTest {

    private final Clock clock = Clock.fixed(Instant.parse("2026-10-18T00:00:00Z"), ZoneOffset.UTC);

    @Test
    void acceptsVerifiedIdentityWithStrictClaims() {
        JwtDecoder decoder = mock(JwtDecoder.class);
        when(decoder.decode("signed-token"))
                .thenReturn(
                        jwt("https://accounts.google.com", true, clock.instant().plusSeconds(60)));
        GoogleIdentityVerifier verifier =
                new GoogleIdentityVerifier(decoder, "client-id", clock, authPolicy());

        assertThat(verifier.verify("signed-token").normalizedEmail())
                .isEqualTo("user@example.test");
    }

    @Test
    void rejectsWrongAudienceIssuerExpiryOrUnverifiedEmail() {
        JwtDecoder decoder = mock(JwtDecoder.class);
        GoogleIdentityVerifier verifier =
                new GoogleIdentityVerifier(decoder, "client-id", clock, authPolicy());
        when(decoder.decode("bad-audience"))
                .thenReturn(
                        jwt(
                                "https://accounts.google.com",
                                true,
                                clock.instant().plusSeconds(60),
                                "other"));
        when(decoder.decode("bad-email"))
                .thenReturn(
                        jwt("https://accounts.google.com", false, clock.instant().plusSeconds(60)));

        assertThatThrownBy(() -> verifier.verify("bad-audience"))
                .isInstanceOf(GoogleIdentityVerifier.InvalidGoogleIdentityException.class);
        assertThatThrownBy(() -> verifier.verify("bad-email"))
                .isInstanceOf(GoogleIdentityVerifier.InvalidGoogleIdentityException.class);
    }

    @Test
    void rejectsMissingAndMalformedClaims() {
        JwtDecoder decoder = mock(JwtDecoder.class);
        GoogleIdentityVerifier verifier =
                new GoogleIdentityVerifier(decoder, "client-id", clock, authPolicy());
        when(decoder.decode("null-issuer"))
                .thenReturn(jwt(null, true, clock.instant().plusSeconds(60)));
        when(decoder.decode("expired"))
                .thenReturn(
                        jwt("https://accounts.google.com", true, clock.instant().minusSeconds(1)));
        when(decoder.decode("unverified"))
                .thenReturn(
                        jwt("https://accounts.google.com", false, clock.instant().plusSeconds(60)));
        when(decoder.decode("malformed"))
                .thenThrow(new org.springframework.security.oauth2.jwt.JwtException("bad"));

        assertThatThrownBy(() -> verifier.verify(null))
                .isInstanceOf(GoogleIdentityVerifier.InvalidGoogleIdentityException.class);
        assertThatThrownBy(() -> verifier.verify("null-issuer"))
                .isInstanceOf(GoogleIdentityVerifier.InvalidGoogleIdentityException.class);
        assertThatThrownBy(() -> verifier.verify("expired"))
                .isInstanceOf(GoogleIdentityVerifier.InvalidGoogleIdentityException.class);
        assertThatThrownBy(() -> verifier.verify("unverified"))
                .isInstanceOf(GoogleIdentityVerifier.InvalidGoogleIdentityException.class);
        assertThatThrownBy(() -> verifier.verify("malformed"))
                .isInstanceOf(GoogleIdentityVerifier.InvalidGoogleIdentityException.class);
    }

    private static Jwt jwt(String issuer, boolean verified, Instant expiry) {
        return jwt(issuer, verified, expiry, "client-id");
    }

    private static Jwt jwt(String issuer, boolean verified, Instant expiry, String audience) {
        Instant issued = Instant.parse("2026-10-17T23:59:00Z");
        Map<String, Object> claims = new java.util.HashMap<>();
        claims.put("iss", issuer);
        claims.put("sub", "google-sub");
        claims.put("aud", List.of(audience));
        claims.put("email", "User@Example.test");
        claims.put("email_verified", verified);
        claims.put("iat", issued.getEpochSecond());
        claims.put("exp", expiry.getEpochSecond());
        return new Jwt("signed-token", issued, expiry, Map.of("alg", "RS256"), claims);
    }
}
