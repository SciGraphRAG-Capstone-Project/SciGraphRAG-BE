package com.scigraphrag.core.modules.identity.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.scigraphrag.core.modules.identity.google.GoogleIdentityVerifier;
import com.scigraphrag.core.modules.identity.jwt.AccessTokenIssuer;
import com.scigraphrag.core.modules.identity.otp.OtpChallengeService;
import com.scigraphrag.core.modules.identity.otp.OtpDeliveryPort;
import com.scigraphrag.core.modules.identity.refresh.RefreshSessionService;
import com.scigraphrag.core.modules.identity.refresh.RefreshTokenService;
import com.scigraphrag.core.modules.identity.repository.AuthPersistenceRepository;
import com.scigraphrag.core.modules.identity.security.LocalCredentialAuthenticator;
import com.scigraphrag.core.modules.identity.security.PasswordCredentialService;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AuthApplicationServiceTest {
    private AuthPersistenceRepository persistence;
    private PasswordCredentialService passwords;
    private LocalCredentialAuthenticator authenticator;
    private OtpChallengeService otp;
    private OtpDeliveryPort delivery;
    private RefreshTokenService refreshTokens;
    private RefreshSessionService refreshSessions;
    private AccessTokenIssuer accessTokens;
    private AuthApplicationService service;
    private AuthPersistenceRepository.UserRecord user;
    private RefreshTokenService.IssuedRefreshToken refresh;

    @BeforeEach
    void setUp() {
        persistence = mock(AuthPersistenceRepository.class);
        passwords = mock(PasswordCredentialService.class);
        authenticator = mock(LocalCredentialAuthenticator.class);
        otp = mock(OtpChallengeService.class);
        delivery = mock(OtpDeliveryPort.class);
        refreshTokens = mock(RefreshTokenService.class);
        refreshSessions = mock(RefreshSessionService.class);
        accessTokens = mock(AccessTokenIssuer.class);
        service =
                new AuthApplicationService(
                        persistence,
                        passwords,
                        authenticator,
                        otp,
                        delivery,
                        refreshTokens,
                        refreshSessions,
                        accessTokens);
        user =
                new AuthPersistenceRepository.UserRecord(
                        UUID.randomUUID(), "a@example.com", "A", "RESEARCHER", "ACTIVE", 0);
        refresh =
                new RefreshTokenService.IssuedRefreshToken(
                        "raw", "digest", Instant.now().plusSeconds(100), null);
        when(passwords.encode(any())).thenReturn("hash");
        when(refreshSessions.start(any(), any())).thenReturn(refresh);
        when(accessTokens.issue(any(), any()))
                .thenReturn(
                        new AccessTokenIssuer.IssuedAccessToken(
                                "access", Instant.now().plusSeconds(600), 600));
    }

    @Test
    void handlesRegistrationVerificationResendAndLogin() {
        when(persistence.findByEmail("a@example.com")).thenReturn(null, user, user);
        service.register("A@EXAMPLE.COM", "long-password", " A ");
        verify(otp).issue(eq("a@example.com"), any(), eq(delivery));
        when(otp.verify(any(), any(), any())).thenReturn(true);
        service.confirm("a@example.com", "123456");
        service.resend("a@example.com");
        when(authenticator.authenticate(any(), any(), any(), any())).thenReturn(user);
        service.login("a@example.com", "long-password", "fp");
        verify(persistence, atLeastOnce()).saveSession(eq(user.id()), any(), any(), any());
    }

    @Test
    void hidesDuplicateAndInvalidCredentials() {
        when(persistence.findByEmail(any())).thenReturn(user);
        assertThatThrownBy(() -> service.register("a@example.com", "long-password", "A"))
                .hasMessage("Invalid credentials");
        when(otp.verify(any(), any(), any())).thenReturn(false);
        assertThatThrownBy(() -> service.confirm("a@example.com", "000000"))
                .hasMessage("Invalid credentials");
        when(persistence.findByEmail(any())).thenReturn(null);
        service.resend("a@example.com");
    }

    @Test
    void handlesGoogleRefreshAndLogout() {
        when(persistence.findByGoogleSubject("sub")).thenReturn(null, user);
        when(persistence.createGoogle(any(), any(), any(), any())).thenReturn(user);
        service.google(new GoogleIdentityVerifier.VerifiedGoogleIdentity("sub", "a@example.com"));
        when(refreshSessions.userId("raw")).thenReturn(user.id());
        when(refreshSessions.rotate(eq("raw"), any())).thenReturn(refresh);
        when(persistence.findById(user.id())).thenReturn(user);
        service.refresh("raw");
        service.logout("raw");
        verify(refreshSessions).logout("raw");
        doThrow(new RefreshSessionService.InvalidRefreshTokenException())
                .when(refreshSessions)
                .userId("bad");
        assertThatThrownBy(() -> service.refresh("bad")).hasMessage("Invalid credentials");
    }

    @Test
    void rejectsInvalidInputsAndInactiveRefreshAndHandlesExistingGoogle() {
        assertThatThrownBy(() -> service.register("bad", "long-password", "A"))
                .hasMessage("Invalid credentials");
        when(persistence.findByGoogleSubject("existing")).thenReturn(user);
        service.google(
                new GoogleIdentityVerifier.VerifiedGoogleIdentity("existing", "a@example.com"));
        when(refreshSessions.userId("inactive")).thenReturn(user.id());
        when(refreshSessions.rotate(eq("inactive"), any())).thenReturn(refresh);
        when(persistence.findById(user.id()))
                .thenReturn(
                        new AuthPersistenceRepository.UserRecord(
                                user.id(),
                                user.email(),
                                user.displayName(),
                                user.role(),
                                "LOCKED",
                                0));
        assertThatThrownBy(() -> service.refresh("inactive")).hasMessage("Invalid credentials");
        service.logout(null);
    }
}
