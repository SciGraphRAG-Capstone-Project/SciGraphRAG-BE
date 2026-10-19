package com.scigraphrag.core.modules.identity.security;

import java.net.URI;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public final class TrustedOriginValidator {
    private final Set<String> trustedOrigins;

    public TrustedOriginValidator() {
        this(Set.of(System.getenv().getOrDefault("CORE_WEB_ORIGIN", "http://localhost:5173")));
    }

    TrustedOriginValidator(Set<String> trustedOrigins) {
        this.trustedOrigins = Set.copyOf(trustedOrigins);
    }

    public boolean isTrusted(String origin, String referer) {
        String candidate =
                origin != null && !origin.isBlank() ? origin : originFromReferer(referer);
        return candidate != null && trustedOrigins.contains(candidate);
    }

    private static String originFromReferer(String referer) {
        if (referer == null || referer.isBlank()) return null;
        try {
            URI uri = URI.create(referer);
            return uri.getScheme() + "://" + uri.getAuthority();
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }
}
