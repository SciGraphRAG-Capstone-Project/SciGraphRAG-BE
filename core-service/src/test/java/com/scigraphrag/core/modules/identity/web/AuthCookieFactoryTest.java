package com.scigraphrag.core.modules.identity.web;

import static com.scigraphrag.core.support.SecurityTestProperties.authPolicy;
import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class AuthCookieFactoryTest {

    private final AuthCookieFactory cookies = new AuthCookieFactory(authPolicy());

    @Test
    void createsAndClearsHostOnlyProtectedRefreshCookie() {
        var created = cookies.create("opaque");
        assertThat(created.isHttpOnly()).isTrue();
        assertThat(created.isSecure()).isTrue();
        assertThat(created.getSameSite()).isEqualTo("Strict");
        assertThat(created.getPath()).isEqualTo("/api/v1/auth");
        assertThat(created.getDomain()).isNull();
        assertThat(created.getMaxAge()).isEqualTo(authPolicy().refreshTokenLifetime());

        assertThat(cookies.clear().getMaxAge().isZero()).isTrue();
    }
}
