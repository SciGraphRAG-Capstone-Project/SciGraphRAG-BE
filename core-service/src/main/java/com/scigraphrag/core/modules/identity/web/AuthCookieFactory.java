package com.scigraphrag.core.modules.identity.web;

import com.scigraphrag.core.config.security.AuthPolicyProperties;
import java.time.Duration;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

/** Owns refresh-cookie serialization at the identity HTTP boundary. */
@Component
@RequiredArgsConstructor
public final class AuthCookieFactory {
    private final AuthPolicyProperties properties;

    public ResponseCookie create(String rawRefreshToken) {
        return base(rawRefreshToken).maxAge(properties.refreshTokenLifetime()).build();
    }

    public ResponseCookie clear() {
        return base("").maxAge(Duration.ZERO).build();
    }

    private ResponseCookie.ResponseCookieBuilder base(String value) {
        return ResponseCookie.from(properties.refreshCookieName(), value)
                .httpOnly(true)
                .secure(properties.refreshCookieSecure())
                .sameSite(properties.refreshCookieSameSite())
                .path(properties.refreshCookiePath());
    }
}
