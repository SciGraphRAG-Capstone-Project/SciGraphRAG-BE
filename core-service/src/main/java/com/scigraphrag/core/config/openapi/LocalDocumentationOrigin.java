package com.scigraphrag.core.config.openapi;

import java.net.URI;
import java.util.Arrays;
import java.util.List;

/** Additional exact browser origin trusted only while local API documentation is enabled. */
public record LocalDocumentationOrigin(List<String> values) {
    public LocalDocumentationOrigin {
        values = List.copyOf(values);
        if (values.isEmpty())
            throw new IllegalArgumentException("At least one documentation origin is required");
        values.forEach(LocalDocumentationOrigin::validateOrigin);
    }

    public LocalDocumentationOrigin(String commaSeparatedValues) {
        this(Arrays.stream(commaSeparatedValues.split(",")).map(String::trim).toList());
    }

    private static void validateOrigin(String value) {
        URI uri = URI.create(value);
        if (!("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
                || uri.getHost() == null
                || uri.getUserInfo() != null
                || uri.getPath() == null
                || !uri.getPath().isEmpty()
                || uri.getQuery() != null
                || uri.getFragment() != null)
            throw new IllegalArgumentException(
                    "Local documentation origin must be an exact origin");
    }
}
