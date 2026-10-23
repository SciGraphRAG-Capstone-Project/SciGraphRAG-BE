package com.scigraphrag.core.config.payment;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class PayosPropertiesTest {
    private static final Duration POSITIVE = Duration.ofSeconds(1);

    @Test
    void rejectsInvalidBaseUrls() {
        assertInvalid(null, POSITIVE, POSITIVE, POSITIVE, "PayOS base URL");
        assertInvalid(URI.create("relative"), POSITIVE, POSITIVE, POSITIVE, "PayOS base URL");
        assertInvalid(
                URI.create("ftp://payos.example"), POSITIVE, POSITIVE, POSITIVE, "PayOS base URL");
    }

    @Test
    void rejectsMissingOrNonPositiveTimeouts() {
        URI origin = URI.create("https://api-merchant.payos.vn");
        assertInvalid(origin, null, POSITIVE, POSITIVE, "Checkout lifetime");
        assertInvalid(origin, Duration.ZERO, POSITIVE, POSITIVE, "Checkout lifetime");
        assertInvalid(origin, Duration.ofSeconds(-1), POSITIVE, POSITIVE, "Checkout lifetime");
        assertInvalid(origin, POSITIVE, null, POSITIVE, "Connect timeout");
        assertInvalid(origin, POSITIVE, Duration.ZERO, POSITIVE, "Connect timeout");
        assertInvalid(origin, POSITIVE, POSITIVE, Duration.ofSeconds(-1), "Read timeout");
    }

    private void assertInvalid(
            URI baseUrl,
            Duration lifetime,
            Duration connectTimeout,
            Duration readTimeout,
            String expectedMessage) {
        assertThatThrownBy(
                        () ->
                                new PayosProperties(
                                        baseUrl,
                                        "client-id",
                                        "api-key-value",
                                        "checksum-key-value",
                                        lifetime,
                                        connectTimeout,
                                        readTimeout))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(expectedMessage);
    }
}
