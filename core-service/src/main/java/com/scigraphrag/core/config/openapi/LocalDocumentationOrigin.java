package com.scigraphrag.core.config.openapi;

import java.net.URI;

/** Additional exact browser origin trusted only while local API documentation is enabled. */
public record LocalDocumentationOrigin(String value) {
    public LocalDocumentationOrigin {
        URI uri = URI.create(value);
        if (!("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
                || uri.getHost() == null
                || uri.getUserInfo() != null
                || uri.getPath() == null
                || !uri.getPath().isEmpty()
                || uri.getQuery() != null
                || uri.getFragment() != null) {
            throw new IllegalArgumentException(
                    "Local documentation origin must be an exact origin");
        }
    }
}
