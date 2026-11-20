package com.scigraphrag.core.modules.identity.security;

import static com.scigraphrag.core.support.SecurityTestProperties.security;
import static org.assertj.core.api.Assertions.assertThat;

import com.scigraphrag.core.config.openapi.LocalDocumentationOrigin;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class TrustedOriginValidatorTest {
    private final TrustedOriginValidator validator =
            new TrustedOriginValidator(security("https://app.example.test"), Optional.empty());

    @Test
    void acceptsExactOriginOrRefererAndRejectsLookalikes() {
        assertThat(validator.isTrusted("https://app.example.test", null)).isTrue();
        assertThat(validator.isTrusted(null, "https://app.example.test/login")).isTrue();
        assertThat(validator.isTrusted("https://app.example.test.evil", null)).isFalse();
        assertThat(validator.isTrusted(null, null)).isFalse();
        assertThat(validator.isTrusted(null, "not a url")).isFalse();
    }

    @Test
    void acceptsConfiguredLocalDocumentationOriginWithoutChangingWebOrigin() {
        TrustedOriginValidator localValidator =
                new TrustedOriginValidator(
                        security("http://localhost:5173"),
                        Optional.of(
                                new LocalDocumentationOrigin(
                                        "http://localhost:8080,http://localhost:8081")));

        assertThat(localValidator.isTrusted("http://localhost:8080", null)).isTrue();
        assertThat(localValidator.isTrusted("http://localhost:8081", null)).isTrue();
        assertThat(localValidator.isTrusted("http://127.0.0.1:8081", null)).isFalse();
    }
}
