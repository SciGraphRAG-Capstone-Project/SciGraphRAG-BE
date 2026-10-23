package com.scigraphrag.core.config.payment;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "core.payment.payos")
public record PayosProperties(
        @NotNull URI baseUrl,
        @NotBlank @Size(min = 8) String clientId,
        @NotBlank @Size(min = 8) String apiKey,
        @NotBlank @Size(min = 16) String checksumKey,
        @NotNull Duration checkoutLifetime,
        @NotNull Duration connectTimeout,
        @NotNull Duration readTimeout) {
    public PayosProperties {
        requireHttpOrigin(baseUrl);
        requirePositive(checkoutLifetime, "Checkout lifetime");
        requirePositive(connectTimeout, "Connect timeout");
        requirePositive(readTimeout, "Read timeout");
    }

    private static void requireHttpOrigin(URI value) {
        if (value == null
                || value.getHost() == null
                || !("http".equalsIgnoreCase(value.getScheme())
                        || "https".equalsIgnoreCase(value.getScheme()))) {
            throw new IllegalArgumentException("PayOS base URL must be an HTTP origin");
        }
    }

    private static void requirePositive(Duration value, String name) {
        if (value == null || value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
    }
}
