package com.scigraphrag.core.config.security;

import static org.hamcrest.Matchers.containsStringIgnoringCase;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.scigraphrag.core.common.exception.GlobalExceptionHandler;
import com.scigraphrag.core.config.TimeConfiguration;
import com.scigraphrag.core.modules.identity.controller.AuthController;
import com.scigraphrag.core.modules.identity.google.GoogleIdentityVerifier;
import com.scigraphrag.core.modules.identity.mapper.AuthMapper;
import com.scigraphrag.core.modules.identity.refresh.RefreshTokenService;
import com.scigraphrag.core.modules.identity.security.AuthCorsConfiguration;
import com.scigraphrag.core.modules.identity.security.TrustedOriginValidator;
import com.scigraphrag.core.modules.identity.service.AuthApplicationService;
import com.scigraphrag.core.modules.identity.service.GoogleIdentityLinkingService;
import com.scigraphrag.core.modules.identity.web.AuthCookieFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import tools.jackson.databind.ObjectMapper;

@SpringJUnitWebConfig(SecurityFilterChainTest.WebConfiguration.class)
@TestPropertySource(
        properties = {
            "core.security.jwt-issuer=https://issuer.example.test",
            "core.security.jwt-audience=scigraphrag-test",
            "core.security.jwt-public-key=test",
            "core.security.jwt-private-key=test",
            "core.security.refresh-token-pepper=test-refresh-pepper",
            "core.security.otp-pepper=test-otp-pepper",
            "core.security.google-client-id=test.apps.googleusercontent.com",
            "core.security.google-jwks-uri=https://google.example.test/jwks",
            "core.security.web-origin=https://app.example.test",
            "core.auth.access-token-lifetime=10m",
            "core.auth.refresh-token-lifetime=14d",
            "core.auth.refresh-token-bytes=32",
            "core.auth.refresh-cookie-name=scigraphrag_refresh",
            "core.auth.refresh-cookie-path=/api/v1/auth",
            "core.auth.refresh-cookie-same-site=Strict",
            "core.auth.refresh-cookie-secure=true",
            "core.auth.otp-lifetime=10m",
            "core.auth.otp-resend-cooldown=60s",
            "core.auth.otp-max-attempts=5",
            "core.auth.login-max-attempts=5",
            "core.auth.login-max-tracked-keys=10000",
            "core.auth.login-attempt-window=15m",
            "core.auth.login-lock-duration=15m",
            "core.auth.google-trusted-issuers[0]=https://accounts.google.com",
            "core.auth.cors-max-age-seconds=3600"
        })
class SecurityFilterChainTest {
    @Autowired private WebApplicationContext context;
    private MockMvc mvc;

    @MockitoBean private AuthApplicationService service;
    @MockitoBean private GoogleIdentityLinkingService googleLinking;
    @MockitoBean private TrustedOriginValidator origins;
    @MockitoBean private GoogleIdentityVerifier google;
    @MockitoBean private AuthMapper mapper;
    @MockitoBean private RefreshTokenService refreshTokens;

    @MockitoBean(name = "accessJwtDecoder")
    private JwtDecoder accessJwtDecoder;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    void protectsNonAuthRoutesWithStableNoStoreJsonError() throws Exception {
        mvc.perform(get("/api/v1/private-resource"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.errorCode").value("AUTHENTICATION_REQUIRED"));
    }

    @Test
    void permitsPublicAuthRouteWithoutCsrfToken() throws Exception {
        mvc.perform(post("/api/v1/auth/register").contentType("application/json").content("{}"))
                .andExpect(status().isUnprocessableContent());
    }

    @Test
    void permitsLocalDocumentationRoutesWithoutBearerAuthentication() throws Exception {
        mvc.perform(get("/v3/api-docs")).andExpect(status().isNoContent());
        mvc.perform(get("/swagger-ui.html")).andExpect(status().isNoContent());
    }

    @Test
    void rejectsUnapprovedCredentialedCorsPreflight() throws Exception {
        mvc.perform(
                        options("/api/v1/auth/token/refresh")
                                .header("Origin", "https://evil.example")
                                .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    @Test
    void permitsIdempotencyKeyOnApprovedCredentialedCorsPreflight() throws Exception {
        mvc.perform(
                        options("/api/v1/auth/register")
                                .header("Origin", "https://app.example.test")
                                .header("Access-Control-Request-Method", "POST")
                                .header(
                                        "Access-Control-Request-Headers",
                                        "authorization,content-type,idempotency-key,x-correlation-id"))
                .andExpect(status().isOk())
                .andExpect(
                        header().string("Access-Control-Allow-Origin", "https://app.example.test"))
                .andExpect(header().string("Access-Control-Allow-Credentials", "true"))
                .andExpect(
                        header().string(
                                        "Access-Control-Allow-Headers",
                                        containsStringIgnoringCase("idempotency-key")));
        verifyNoInteractions(service);
    }

    @Test
    void rejectsCookieOperationWithoutTrustedOriginBeforeController() throws Exception {
        mvc.perform(post("/api/v1/auth/token/refresh"))
                .andExpect(status().isForbidden())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.errorCode").value("CSRF_VALIDATION_FAILED"));
        verifyNoInteractions(service);
    }

    @Test
    void rejectsLogoutAllWithoutTrustedOriginBeforeBearerAuthentication() throws Exception {
        mvc.perform(post("/api/v1/auth/logout-all"))
                .andExpect(status().isForbidden())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.errorCode").value("CSRF_VALIDATION_FAILED"));
        verifyNoInteractions(service);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    @EnableWebSecurity
    @EnableConfigurationProperties({CoreSecurityProperties.class, AuthPolicyProperties.class})
    @Import({
        AuthController.class,
        AuthCookieFactory.class,
        SecurityConfiguration.class,
        SecurityErrorWriter.class,
        AuthCorsConfiguration.class,
        TimeConfiguration.class,
        GlobalExceptionHandler.class
    })
    static class WebConfiguration {
        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        DocumentationRouteProbe documentationRouteProbe() {
            return new DocumentationRouteProbe();
        }
    }

    @RestController
    static class DocumentationRouteProbe {
        @GetMapping({"/v3/api-docs", "/swagger-ui.html"})
        @ResponseStatus(HttpStatus.NO_CONTENT)
        void documentationRoute() {}
    }
}
