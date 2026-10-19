package com.scigraphrag.core.modules.identity.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;
import org.junit.jupiter.api.Test;

class TrustedOriginValidatorTest {
    private final TrustedOriginValidator validator =
            new TrustedOriginValidator(Set.of("https://app.example.test"));

    @Test
    void acceptsExactOriginOrRefererAndRejectsLookalikes() {
        assertThat(validator.isTrusted("https://app.example.test", null)).isTrue();
        assertThat(validator.isTrusted(null, "https://app.example.test/login")).isTrue();
        assertThat(validator.isTrusted("https://app.example.test.evil", null)).isFalse();
        assertThat(validator.isTrusted(null, null)).isFalse();
        assertThat(validator.isTrusted(null, "not a url")).isFalse();
    }
}
