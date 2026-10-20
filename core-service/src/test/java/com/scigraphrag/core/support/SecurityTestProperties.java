package com.scigraphrag.core.support;

import com.scigraphrag.core.config.security.AuthPolicyProperties;
import com.scigraphrag.core.config.security.CoreSecurityProperties;
import java.time.Duration;
import java.util.List;

public final class SecurityTestProperties {
    private SecurityTestProperties() {}

    public static CoreSecurityProperties security() {
        return new CoreSecurityProperties(
                "https://issuer.example.test",
                "test-audience",
                "test-public-key",
                "test-private-key",
                "test-refresh-pepper",
                "test-otp-pepper",
                "client-id",
                "https://google.example.test/jwks",
                "https://app.example.test");
    }

    public static CoreSecurityProperties security(String webOrigin) {
        CoreSecurityProperties value = security();
        return new CoreSecurityProperties(
                value.jwtIssuer(),
                value.jwtAudience(),
                value.jwtPublicKey(),
                value.jwtPrivateKey(),
                value.refreshTokenPepper(),
                value.otpPepper(),
                value.googleClientId(),
                value.googleJwksUri(),
                webOrigin);
    }

    public static AuthPolicyProperties authPolicy() {
        return authPolicy(Duration.ofDays(14), true);
    }

    public static AuthPolicyProperties authPolicy(Duration refreshLifetime, boolean secureCookie) {
        return new AuthPolicyProperties(
                Duration.ofMinutes(10),
                refreshLifetime,
                32,
                "scigraphrag_refresh",
                "/api/v1/auth",
                "Strict",
                secureCookie,
                Duration.ofMinutes(10),
                Duration.ofSeconds(60),
                5,
                5,
                10_000,
                Duration.ofMinutes(15),
                Duration.ofMinutes(15),
                List.of("https://accounts.google.com", "accounts.google.com"),
                3600);
    }
}
