package com.scigraphrag.core.modules.identity.refresh;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Service;

/** Creates opaque refresh credentials and exposes only a keyed digest to persistence. */
@Service
public final class RefreshTokenService {

    public static final String COOKIE_NAME = "__Host-scigraph-refresh";
    public static final String COOKIE_PATH = "/api/v1/auth";
    private static final int TOKEN_BYTES = 32;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final byte[] pepper;
    private final Duration lifetime;
    private final boolean secure;

    public RefreshTokenService() {
        this(
                System.getenv()
                        .getOrDefault(
                                "CORE_REFRESH_TOKEN_PEPPER", "local-test-only-refresh-pepper"),
                Duration.ofDays(14),
                true);
    }

    RefreshTokenService(String pepper, Duration lifetime, boolean secure) {
        if (pepper == null || pepper.isBlank() || lifetime.isNegative() || lifetime.isZero()) {
            throw new IllegalArgumentException("Invalid refresh-token configuration");
        }
        this.pepper = pepper.getBytes(StandardCharsets.UTF_8);
        this.lifetime = lifetime;
        this.secure = secure;
    }

    public IssuedRefreshToken issue(Instant now) {
        byte[] raw = new byte[TOKEN_BYTES];
        RANDOM.nextBytes(raw);
        String value = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        return new IssuedRefreshToken(
                value, digest(value), now.plus(lifetime), cookie(value, now.plus(lifetime)));
    }

    public String digest(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new IllegalArgumentException("Refresh token is required");
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(pepper, "HmacSHA256"));
            return Base64.getUrlEncoder()
                    .withoutPadding()
                    .encodeToString(mac.doFinal(rawToken.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Refresh digest unavailable", exception);
        }
    }

    public boolean matches(String rawToken, String expectedDigest) {
        return rawToken != null
                && expectedDigest != null
                && MessageDigest.isEqual(
                        digest(rawToken).getBytes(StandardCharsets.US_ASCII),
                        expectedDigest.getBytes(StandardCharsets.US_ASCII));
    }

    public ResponseCookie clearCookie() {
        return ResponseCookie.from(COOKIE_NAME, "")
                .httpOnly(true)
                .secure(secure)
                .sameSite("Strict")
                .path(COOKIE_PATH)
                .maxAge(Duration.ZERO)
                .build();
    }

    private ResponseCookie cookie(String value, Instant expiresAt) {
        return ResponseCookie.from(COOKIE_NAME, value)
                .httpOnly(true)
                .secure(secure)
                .sameSite("Strict")
                .path(COOKIE_PATH)
                .maxAge(lifetime)
                .build();
    }

    public record IssuedRefreshToken(
            String rawValue, String digest, Instant expiresAt, ResponseCookie cookie) {}
}
