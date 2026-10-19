package com.scigraphrag.core.modules.identity.security;

import java.util.Map;
import org.springframework.http.HttpHeaders;

/** Shared response/request policy for the browser authentication boundary. */
public final class AuthSecurityPolicy {
    public static final String CSRF_VALIDATION_FAILED = "CSRF_VALIDATION_FAILED";

    private final TrustedOriginValidator origins;

    public AuthSecurityPolicy(TrustedOriginValidator origins) {
        this.origins = origins;
    }

    public void requireTrustedBrowser(String origin, String referer) {
        if (!origins.isTrusted(origin, referer)) {
            throw new CsrfValidationException();
        }
    }

    public Map<String, String> noStoreHeaders() {
        return Map.of(HttpHeaders.CACHE_CONTROL, "no-store", HttpHeaders.PRAGMA, "no-cache");
    }

    public static final class CsrfValidationException extends RuntimeException {
        public CsrfValidationException() {
            super(CSRF_VALIDATION_FAILED);
        }
    }
}
