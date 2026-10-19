package com.scigraphrag.core.modules.identity.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.scigraphrag.core.modules.identity.dto.request.ConfirmOtpRequest;
import com.scigraphrag.core.modules.identity.dto.request.GoogleLoginRequest;
import com.scigraphrag.core.modules.identity.dto.request.LoginRequest;
import com.scigraphrag.core.modules.identity.dto.request.RegisterRequest;
import com.scigraphrag.core.modules.identity.dto.request.ResendOtpRequest;
import com.scigraphrag.core.modules.identity.dto.response.TokenResponse;
import com.scigraphrag.core.modules.identity.google.GoogleIdentityVerifier;
import com.scigraphrag.core.modules.identity.jwt.AccessTokenIssuer;
import com.scigraphrag.core.modules.identity.mapper.AuthMapper;
import com.scigraphrag.core.modules.identity.refresh.RefreshTokenService;
import com.scigraphrag.core.modules.identity.security.TrustedOriginValidator;
import com.scigraphrag.core.modules.identity.service.AuthApplicationService;
import java.time.Instant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseCookie;
import org.springframework.mock.web.MockHttpServletRequest;

class AuthControllerTest {
    private AuthApplicationService service;
    private GoogleIdentityVerifier google;
    private AuthMapper mapper;
    private AuthController controller;
    private AuthApplicationService.Session session;

    @BeforeEach
    void setUp() {
        service = mock(AuthApplicationService.class);
        google = mock(GoogleIdentityVerifier.class);
        mapper = mock(AuthMapper.class);
        controller = new AuthController(service, new TrustedOriginValidator(), google, mapper);
        AccessTokenIssuer.IssuedAccessToken access =
                new AccessTokenIssuer.IssuedAccessToken(
                        "access", Instant.now().plusSeconds(600), 600);
        RefreshTokenService.IssuedRefreshToken refresh =
                new RefreshTokenService.IssuedRefreshToken(
                        "opaque",
                        "digest",
                        Instant.now().plusSeconds(1000),
                        ResponseCookie.from("__Host-scigraph-refresh", "opaque")
                                .httpOnly(true)
                                .secure(true)
                                .sameSite("Strict")
                                .path("/api/v1/auth")
                                .build());
        session = new AuthApplicationService.Session(access, refresh);
    }

    @Test
    void exposesAllAuthResponsesWithoutRefreshTokenInJson() throws Exception {
        when(service.login(any(), any(), any())).thenReturn(session);
        when(service.google(any())).thenReturn(session);
        when(service.refresh(any())).thenReturn(session);
        when(google.verify("id-token"))
                .thenReturn(
                        new GoogleIdentityVerifier.VerifiedGoogleIdentity("sub", "a@example.com"));
        when(mapper.toTokenResponse(any())).thenReturn(new TokenResponse("access", 600));

        assertThat(
                        controller
                                .register(
                                        new RegisterRequest("a@example.com", "long-password", "A"))
                                .getStatusCode()
                                .value())
                .isEqualTo(202);
        assertThat(
                        controller
                                .confirm(new ConfirmOtpRequest("a@example.com", "123456"))
                                .getStatusCode()
                                .value())
                .isEqualTo(200);
        assertThat(controller.resend(new ResendOtpRequest("a@example.com")).getStatusCode().value())
                .isEqualTo(202);
        assertThat(
                        controller
                                .login(
                                        new LoginRequest("a@example.com", "long-password"),
                                        new MockHttpServletRequest())
                                .getHeaders()
                                .getFirst("Set-Cookie"))
                .contains("HttpOnly", "Secure", "SameSite=Strict");
        assertThat(
                        controller
                                .google(new GoogleLoginRequest("id-token"))
                                .getBody()
                                .data()
                                .accessToken())
                .isEqualTo("access");
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Origin", "http://localhost:5173");
        assertThat(controller.refresh("opaque", request).getHeaders().getFirst("Cache-Control"))
                .isEqualTo("no-store");
        assertThat(controller.logout("opaque", request).getStatusCode().value()).isEqualTo(204);
        verify(service).logout("opaque");
    }

    @Test
    void rejectsRefreshAndLogoutWithoutTrustedOrigin() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        assertThatThrownBy(() -> controller.refresh("opaque", request))
                .hasMessage("Request origin is not trusted");
        assertThatThrownBy(() -> controller.logout("opaque", request))
                .hasMessage("Request origin is not trusted");
    }
}
