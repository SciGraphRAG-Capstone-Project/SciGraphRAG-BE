package com.scigraphrag.gateway;

import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webflux.test.autoconfigure.WebFluxTest;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.reactive.ReactiveOAuth2ResourceServerAutoConfiguration;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerAutoConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import reactor.core.publisher.Mono;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;
import com.scigraphrag.gateway.security.GatewaySecurityConfiguration;
import com.scigraphrag.gateway.config.GatewayCorsConfiguration;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;

@WebFluxTest(excludeAutoConfiguration = {
    ReactiveOAuth2ResourceServerAutoConfiguration.class,
    OAuth2ResourceServerAutoConfiguration.class
})
@Import({GatewaySecurityConfiguration.class, GatewayCorsConfiguration.class, GatewaySecurityConfigurationTest.SecurityTestConfiguration.class, GatewaySecurityConfigurationTest.TestApiController.class})
@org.springframework.test.context.TestPropertySource(properties = "gateway.security.allowed-origins=http://localhost:5173")
class GatewaySecurityConfigurationTest {
    @Autowired private WebTestClient client;

    @MockitoBean private ReactiveJwtDecoder jwtDecoder;

    @TestConfiguration
    @EnableWebFluxSecurity
    static class SecurityTestConfiguration {
    }

    @RestController
    static class TestApiController {
        @GetMapping("/api/v1/projects")
        String projects() {
            return "ok";
        }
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
    void sendsCorsHeadersOnAuthenticationErrors() {
        client.get().uri("http://localhost:8080/api/v1/projects")
                .header(HttpHeaders.ORIGIN, "http://localhost:5173")
                .exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "http://localhost:5173")
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true");

        when(jwtDecoder.decode("malformed"))
                .thenReturn(Mono.error(new BadJwtException("Invalid token")));
        client.get().uri("http://localhost:8080/api/v1/projects")
                .header(HttpHeaders.ORIGIN, "http://localhost:5173")
                .header(HttpHeaders.AUTHORIZATION, "Bearer malformed")
                .exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "http://localhost:5173")
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true");

        client.get().uri("http://localhost:8080/api/v1/projects")
                .header(HttpHeaders.ORIGIN, "http://untrusted.example")
                .exchange()
                .expectStatus().isForbidden()
                .expectHeader().doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN);
    }

    @Test
    void permitsCorsPreflightForAllowedFrontend() {
        client.options().uri("http://localhost:8080/api/v1/projects")
                .header(HttpHeaders.ORIGIN, "http://localhost:5173")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "GET")
                .header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "authorization")
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "http://localhost:5173")
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true");
    }

    @Test
    void allowsOnlyApprovedAnonymousAuthOperations() {
        client.post().uri("/api/v1/auth/login").exchange().expectStatus().isNotFound();
        client.post().uri("/api/v1/auth/password/change").exchange().expectStatus().isUnauthorized();
    }
}
