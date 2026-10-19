package com.scigraphrag.core.modules.identity.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class AuthSecurityCatalogTest {
    @Test
    void refreshAndLogoutRequireTrustedOriginAndAuthenticationResponsesAreNotCacheable() {
        AuthSecurityPolicy policy =
                new AuthSecurityPolicy(
                        new TrustedOriginValidator(Set.of("https://app.example.test")));
        policy.requireTrustedBrowser("https://app.example.test", null);
        assertThatThrownBy(() -> policy.requireTrustedBrowser("https://evil.example", null))
                .isInstanceOf(AuthSecurityPolicy.CsrfValidationException.class)
                .hasMessage(AuthSecurityPolicy.CSRF_VALIDATION_FAILED);
        assertThat(policy.noStoreHeaders())
                .containsExactlyInAnyOrderEntriesOf(
                        Map.of("Cache-Control", "no-store", "Pragma", "no-cache"));
    }
}
