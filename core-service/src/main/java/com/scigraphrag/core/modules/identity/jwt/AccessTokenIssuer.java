package com.scigraphrag.core.modules.identity.jwt;

import com.scigraphrag.core.config.security.AuthPolicyProperties;
import com.scigraphrag.core.config.security.CoreSecurityProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;

/** Issues short-lived asymmetric access tokens with only stable authentication claims. */
public final class AccessTokenIssuer {

    private final JwtEncoder encoder;
    private final String issuer;
    private final String audience;
    private final Clock clock;
    private final Duration lifetime;

    public AccessTokenIssuer(
            JwtEncoder encoder,
            CoreSecurityProperties securityProperties,
            AuthPolicyProperties policyProperties,
            Clock clock) {
        this(
                encoder,
                securityProperties.jwtIssuer(),
                securityProperties.jwtAudience(),
                clock,
                policyProperties.accessTokenLifetime());
    }

    AccessTokenIssuer(
            JwtEncoder encoder, String issuer, String audience, Clock clock, Duration lifetime) {
        if (lifetime.isNegative()
                || lifetime.isZero()
                || lifetime.compareTo(Duration.ofMinutes(15)) > 0) {
            throw new IllegalArgumentException("Access token lifetime must be short");
        }
        this.encoder = encoder;
        this.issuer = issuer;
        this.audience = audience;
        this.clock = clock;
        this.lifetime = lifetime;
    }

    public IssuedAccessToken issue(UUID userId, String systemRole, int tokenVersion) {
        Instant issuedAt = clock.instant();
        Instant expiresAt = issuedAt.plus(lifetime);
        JwtClaimsSet claims =
                JwtClaimsSet.builder()
                        .issuer(issuer)
                        .subject(userId.toString())
                        .audience(java.util.List.of(audience))
                        .issuedAt(issuedAt)
                        .expiresAt(expiresAt)
                        .id(UUID.randomUUID().toString())
                        .claim("role", systemRole)
                        .claim("ver", tokenVersion)
                        .build();
        Jwt token =
                encoder.encode(
                        JwtEncoderParameters.from(
                                JwsHeader.with(SignatureAlgorithm.RS256).build(), claims));
        return new IssuedAccessToken(token.getTokenValue(), expiresAt, lifetime.toSeconds());
    }

    public record IssuedAccessToken(String value, Instant expiresAt, long expiresInSeconds) {}
}
