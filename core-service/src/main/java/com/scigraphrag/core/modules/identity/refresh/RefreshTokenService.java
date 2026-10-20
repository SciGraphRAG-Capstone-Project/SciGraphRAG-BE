package com.scigraphrag.core.modules.identity.refresh;

import com.scigraphrag.core.config.security.AuthPolicyProperties;
import com.scigraphrag.core.config.security.CoreSecurityProperties;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** Creates opaque refresh credentials and exposes only a keyed digest to persistence. */
@Service
@RequiredArgsConstructor
public final class RefreshTokenService {
    private static final SecureRandom RANDOM = new SecureRandom();

    private final CoreSecurityProperties securityProperties;
    private final AuthPolicyProperties policyProperties;

    public IssuedRefreshToken issue(Instant now) {
        byte[] raw = new byte[policyProperties.refreshTokenBytes()];
        RANDOM.nextBytes(raw);
        String value = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        return new IssuedRefreshToken(
                value, digest(value), now.plus(policyProperties.refreshTokenLifetime()));
    }

    public String digest(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new IllegalArgumentException("Refresh token is required");
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(
                    new SecretKeySpec(
                            securityProperties
                                    .refreshTokenPepper()
                                    .getBytes(StandardCharsets.UTF_8),
                            "HmacSHA256"));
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

    public record IssuedRefreshToken(String rawValue, String digest, Instant expiresAt) {}
}
