package com.scigraphrag.core.modules.identity.controller;

import static com.scigraphrag.core.support.SecurityTestProperties.authPolicy;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.scigraphrag.core.modules.identity.dto.request.*;
import com.scigraphrag.core.modules.identity.dto.response.*;
import com.scigraphrag.core.modules.identity.mapper.AuthMapper;
import com.scigraphrag.core.modules.identity.service.AuthApplicationService;
import com.scigraphrag.core.modules.identity.service.GoogleIdentityLinkingService;
import com.scigraphrag.core.modules.identity.web.AuthCookieFactory;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class AuthControllerTest {
    private AuthApplicationService service;
    private AuthMapper mapper;
    private AuthCookieFactory cookies;
    private GoogleIdentityLinkingService googleLinking;
    private AuthController controller;
    private AuthApplicationService.Session session;
    private AuthApplicationService.AuthenticatedUser user;
    private final Instant now = Instant.parse("2026-10-20T00:00:00Z");

    @BeforeEach
    void setUp() {
        service = mock(AuthApplicationService.class);
        mapper = mock(AuthMapper.class);
        cookies = new AuthCookieFactory(authPolicy());
        googleLinking = mock(GoogleIdentityLinkingService.class);
        controller = new AuthController(service, googleLinking, mapper, cookies);
        user =
                new AuthApplicationService.AuthenticatedUser(
                        UUID.randomUUID(),
                        "a@example.com",
                        "A",
                        "RESEARCHER",
                        "ACTIVE",
                        0,
                        now,
                        now);
        session =
                new AuthApplicationService.Session(
                        "access", 600, "opaque", now.plusSeconds(1000), user);
    }

    @Test
    void matchesApprovedAuthContractAndNeverReturnsRefreshTokenInJson() {
        var challenge =
                new AuthApplicationService.OtpChallenge(
                        UUID.randomUUID(),
                        "a***@example.com",
                        "REGISTER",
                        now.plusSeconds(600),
                        now.plusSeconds(60));
        when(service.register(any(), any(), any())).thenReturn(challenge);
        when(service.confirm(any(), any())).thenReturn(user);
        when(service.resend(any())).thenReturn(challenge);
        when(service.login(any(), any(), any())).thenReturn(session);
        when(service.google("id-token")).thenReturn(session);
        when(service.refresh(any(), any())).thenReturn(session);
        OtpChallengeResponse challengeResponse =
                new OtpChallengeResponse(
                        challenge.id(),
                        challenge.emailMasked(),
                        "REGISTER",
                        challenge.expiresAt(),
                        challenge.resendAvailableAt());
        when(mapper.toOtpChallengeResponse(challenge)).thenReturn(challengeResponse);
        UserResponse userResponse =
                new UserResponse(
                        user.id(),
                        user.email(),
                        user.displayName(),
                        user.role(),
                        user.status(),
                        now,
                        now);
        when(mapper.toUserResponse(user)).thenReturn(userResponse);
        when(mapper.toTokenResponse(session))
                .thenReturn(
                        new TokenResponse(
                                "Bearer", "access", 600, now.plusSeconds(1000), userResponse));

        assertThat(
                        controller
                                .register(new RegisterRequest("a@example.com", "password", "A"))
                                .getStatusCode()
                                .value())
                .isEqualTo(201);
        assertThat(
                        controller
                                .confirm(new ConfirmOtpRequest("a@example.com", "123456"))
                                .getBody()
                                .data())
                .isEqualTo(userResponse);
        assertThat(controller.resend(new ResendOtpRequest("a@example.com")).getStatusCode().value())
                .isEqualTo(200);
        assertThat(
                        controller
                                .login(
                                        new LoginRequest("a@example.com", "password"),
                                        new MockHttpServletRequest())
                                .getHeaders()
                                .getFirst("Set-Cookie"))
                .contains("scigraphrag_refresh", "HttpOnly", "Secure", "SameSite=Strict");
        assertThat(
                        controller
                                .google(new GoogleLoginRequest("id-token"))
                                .getBody()
                                .data()
                                .accessToken())
                .isEqualTo("access");

        MockHttpServletRequest request = new MockHttpServletRequest();
        assertThat(controller.refresh("opaque", request).getHeaders().getFirst("Cache-Control"))
                .isEqualTo("no-store");
        assertThat(controller.logout("opaque", request).getStatusCode().value()).isEqualTo(200);
        assertThat(controller.logoutAll(user.id(), "opaque").getStatusCode().value())
                .isEqualTo(200);
        verify(service).logout("opaque");
        verify(service).logoutAll(user.id(), "opaque");
        verify(service).google("id-token");
    }
}
