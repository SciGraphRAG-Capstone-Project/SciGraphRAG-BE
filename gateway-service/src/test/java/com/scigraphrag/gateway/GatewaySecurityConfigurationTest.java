package com.scigraphrag.gateway;

import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webflux.test.autoconfigure.WebFluxTest;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.reactive.ReactiveOAuth2ResourceServerAutoConfiguration;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerAutoConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import reactor.core.publisher.Mono;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;
import com.scigraphrag.gateway.security.GatewaySecurityConfiguration;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;

@WebFluxTest(excludeAutoConfiguration = {
    ReactiveOAuth2ResourceServerAutoConfiguration.class,
    OAuth2ResourceServerAutoConfiguration.class
})
@Import({GatewaySecurityConfiguration.class, GatewaySecurityConfigurationTest.SecurityTestConfiguration.class})
class GatewaySecurityConfigurationTest {
    @Autowired private WebTestClient client;

    @MockitoBean private ReactiveJwtDecoder jwtDecoder;

    @TestConfiguration
    @EnableWebFluxSecurity
    static class SecurityTestConfiguration {
    }

    @Test
    void deniesPrivateAndUnknownRoutes() {
        client.get().uri("/internal/v1/papers").exchange().expectStatus().isUnauthorized();
        client.get().uri("/actuator/env").exchange().expectStatus().isUnauthorized();
    }

    @Test
    void requiresValidJwtForProtectedPublicRoutes() {
        client.get().uri("/api/v1/projects").exchange().expectStatus().isUnauthorized();
        when(jwtDecoder.decode("malformed"))
                .thenReturn(Mono.error(new BadJwtException("Invalid token")));
        client.get().uri("/api/v1/projects")
                .header(HttpHeaders.AUTHORIZATION, "Bearer malformed")
                .exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void allowsOnlyApprovedAnonymousAuthOperations() {
        client.post().uri("/api/v1/auth/login").exchange().expectStatus().isNotFound();
        client.post().uri("/api/v1/auth/password/change").exchange().expectStatus().isUnauthorized();
    }
}
