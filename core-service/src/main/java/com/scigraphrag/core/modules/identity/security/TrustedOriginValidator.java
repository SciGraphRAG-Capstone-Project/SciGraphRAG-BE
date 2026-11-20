package com.scigraphrag.core.modules.identity.security;

import com.scigraphrag.core.config.openapi.LocalDocumentationOrigin;
import com.scigraphrag.core.config.security.CoreSecurityProperties;
import java.net.URI;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public final class TrustedOriginValidator {
    private final CoreSecurityProperties properties;
    private final Optional<LocalDocumentationOrigin> localDocumentationOrigin;

    public boolean isTrusted(String origin, String referer) {
        String candidate =
                origin != null && !origin.isBlank() ? origin : originFromReferer(referer);
        return candidate != null
                && (properties.webOrigin().equals(candidate)
                        || localDocumentationOrigin.map(LocalDocumentationOrigin::values).stream()
                                .flatMap(java.util.Collection::stream)
                                .anyMatch(candidate::equals));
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
