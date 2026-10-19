package com.scigraphrag.core.modules.identity.google;

import java.time.Clock;
import java.util.List;
import java.util.Objects;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

/** Validates Google identity tokens through a signature-verifying decoder and strict claims. */
public final class GoogleIdentityVerifier {

    private static final List<String> TRUSTED_ISSUERS =
            List.of("https://accounts.google.com", "accounts.google.com");

    private final JwtDecoder decoder;
    private final String audience;
    private final Clock clock;

    public GoogleIdentityVerifier(JwtDecoder decoder, GoogleIdentityProperties properties) {
        this(decoder, properties.clientId(), Clock.systemUTC());
    }

    GoogleIdentityVerifier(JwtDecoder decoder, String audience, Clock clock) {
        this.decoder = Objects.requireNonNull(decoder, "decoder");
        this.audience = Objects.requireNonNull(audience, "audience");
        this.clock = clock;
    }

    public VerifiedGoogleIdentity verify(String rawIdToken) {
        if (rawIdToken == null || rawIdToken.isBlank()) {
            throw new InvalidGoogleIdentityException();
        }
        try {
            Jwt jwt = decoder.decode(rawIdToken);
            if (!TRUSTED_ISSUERS.contains(jwt.getIssuer() == null ? "" : jwt.getIssuer().toString())
                    || !jwt.getAudience().contains(audience)
                    || jwt.getSubject() == null
                    || jwt.getExpiresAt() == null
                    || !jwt.getExpiresAt().isAfter(clock.instant())
                    || !Boolean.TRUE.equals(jwt.getClaimAsBoolean("email_verified"))) {
                throw new InvalidGoogleIdentityException();
            }
            String email = jwt.getClaimAsString("email");
            if (email == null || email.isBlank()) {
                throw new InvalidGoogleIdentityException();
            }
            return new VerifiedGoogleIdentity(
                    jwt.getSubject(), email.trim().toLowerCase(java.util.Locale.ROOT));
        } catch (JwtException | IllegalArgumentException exception) {
            throw new InvalidGoogleIdentityException();
        }
    }

    public record VerifiedGoogleIdentity(String subject, String normalizedEmail) {}

    public record GoogleIdentityProperties(String clientId) {}

    public static final class InvalidGoogleIdentityException extends RuntimeException {
        public InvalidGoogleIdentityException() {
            super("Invalid identity credential");
        }
    }
}
