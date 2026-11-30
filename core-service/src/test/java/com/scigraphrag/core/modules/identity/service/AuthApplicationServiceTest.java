package com.scigraphrag.core.modules.identity.service;

import static com.scigraphrag.core.support.SecurityTestProperties.authPolicy;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.identity.entity.AuthIdentityEntity;
import com.scigraphrag.core.modules.identity.entity.UserEntity;
import com.scigraphrag.core.modules.identity.enums.AuthProvider;
import com.scigraphrag.core.modules.identity.enums.UserStatus;
import com.scigraphrag.core.modules.identity.enums.UserSystemRole;
import com.scigraphrag.core.modules.identity.google.GoogleIdentityVerifier;
import com.scigraphrag.core.modules.identity.jwt.AccessTokenIssuer;
import com.scigraphrag.core.modules.identity.otp.OtpChallengeService;
import com.scigraphrag.core.modules.identity.otp.OtpDeliveryPort;
import com.scigraphrag.core.modules.identity.otp.OtpPurpose;
import com.scigraphrag.core.modules.identity.refresh.RefreshSessionService;
import com.scigraphrag.core.modules.identity.refresh.RefreshTokenService;
import com.scigraphrag.core.modules.identity.repository.AuthIdentityJpaRepository;
import com.scigraphrag.core.modules.identity.repository.UserJpaRepository;
import com.scigraphrag.core.modules.identity.security.LocalCredentialAuthenticator;
import com.scigraphrag.core.modules.identity.security.PasswordCredentialService;
import com.scigraphrag.core.modules.identity.service.impl.AuthApplicationServiceImpl;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class AuthApplicationServiceTest {
    private UserJpaRepository users;
    private AuthIdentityJpaRepository identities;
    private LocalCredentialAuthenticator authenticator;
    private OtpChallengeService otp;
    private RefreshSessionService refreshSessions;
    private PasswordCredentialService passwords;
    private GoogleIdentityVerifier googleIdentityVerifier;
    private AuthApplicationService service;
    private UserEntity userEntity;
    private AuthApplicationService.AuthenticatedUser user;
    private RefreshTokenService.IssuedRefreshToken refresh;
    private final Instant now = Instant.parse("2026-10-20T00:00:00Z");

    @BeforeEach
    void setUp() {
        users = mock(UserJpaRepository.class);
        identities = mock(AuthIdentityJpaRepository.class);
        passwords = mock(PasswordCredentialService.class);
        authenticator = mock(LocalCredentialAuthenticator.class);
        otp = mock(OtpChallengeService.class);
        OtpDeliveryPort delivery = mock(OtpDeliveryPort.class);
        refreshSessions = mock(RefreshSessionService.class);
        AccessTokenIssuer accessTokens = mock(AccessTokenIssuer.class);
        googleIdentityVerifier = mock(GoogleIdentityVerifier.class);
        service =
                new AuthApplicationServiceImpl(
                        users,
                        identities,
                        passwords,
                        authenticator,
                        otp,
                        delivery,
                        refreshSessions,
                        accessTokens,
                        googleIdentityVerifier,
                        authPolicy(),
                        Clock.fixed(now, ZoneOffset.UTC),
                        mock(AuditService.class));
        userEntity =
                UserEntity.create(
                        UUID.randomUUID(),
                        "a@example.com",
                        "A",
                        UserSystemRole.RESEARCHER,
                        UserStatus.ACTIVE,
                        now);
        user =
                new AuthApplicationService.AuthenticatedUser(
                        userEntity.getId(),
                        "a@example.com",
                        "A",
                        "RESEARCHER",
                        "ACTIVE",
                        0,
                        now,
                        now);
        refresh = new RefreshTokenService.IssuedRefreshToken("raw", "digest", now.plusSeconds(100));
        when(passwords.encode(any())).thenReturn("hash");
        when(users.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(refreshSessions.start(any(), any(), any())).thenReturn(refresh);
        when(accessTokens.issue(any(), any(), anyInt()))
                .thenReturn(
                        new AccessTokenIssuer.IssuedAccessToken(
                                "access", now.plusSeconds(600), 600));
    }

    @Test
    void passwordResetRequestDoesNotRevealUnknownAccounts() {
        service.requestPasswordReset("unknown@example.com");
        verifyNoInteractions(otp);

        when(users.findByNormalizedEmail("a@example.com")).thenReturn(Optional.of(userEntity));
        when(identities.findByProviderAndProviderSubject(AuthProvider.LOCAL, "a@example.com"))
                .thenReturn(Optional.of(localIdentity()));
        service.requestPasswordReset("A@example.com");
        verify(otp).resend(eq("a@example.com"), eq(OtpPurpose.PASSWORD_RESET), any());
    }

    @Test
    void passwordResetDoesNotIssueCodeForInactiveOrNonLocalAccount() {
        when(users.findByNormalizedEmail("a@example.com")).thenReturn(Optional.of(userEntity));
        service.requestPasswordReset("a@example.com");
        verifyNoInteractions(otp);
        userEntity.changeStatus(UserStatus.SUSPENDED, now);
        service.requestPasswordReset("a@example.com");
        verifyNoInteractions(otp);
    }

    @Test
    void passwordResetConsumesOtpAndRevokesEverySession() {
        when(otp.verify("a@example.com", OtpPurpose.PASSWORD_RESET, "123456")).thenReturn(true);
        when(users.findByNormalizedEmail("a@example.com")).thenReturn(Optional.of(userEntity));
        AuthIdentityEntity identity = localIdentity();
        when(identities.findByProviderAndProviderSubject(AuthProvider.LOCAL, "a@example.com"))
                .thenReturn(Optional.of(identity));

        service.confirmPasswordReset("a@example.com", "123456", "new-password");
        assertThat(identity.getPasswordHash()).isEqualTo("hash");
        assertThat(userEntity.getTokenVersion()).isEqualTo(1);
        verify(refreshSessions).revokeUser(userEntity.getId(), now);
    }

    @Test
    void invalidResetOtpAndWrongCurrentPasswordDoNotRevokeSessions() {
        assertThatThrownBy(
                        () ->
                                service.confirmPasswordReset(
                                        "a@example.com", "000000", "new-password"))
                .isInstanceOf(RuntimeException.class);
        when(users.findById(userEntity.getId())).thenReturn(Optional.of(userEntity));
        when(identities.findByProviderAndProviderSubject(AuthProvider.LOCAL, "a@example.com"))
                .thenReturn(Optional.of(localIdentity()));
        assertThatThrownBy(
                        () -> service.changePassword(userEntity.getId(), "wrong", "new-password"))
                .isInstanceOf(RuntimeException.class);
        verify(refreshSessions, never()).revokeUser(any(), any());
    }

    @Test
    void changePasswordRequiresCurrentPasswordAndRevokesSessions() {
        when(users.findById(userEntity.getId())).thenReturn(Optional.of(userEntity));
        AuthIdentityEntity identity = localIdentity();
        when(identities.findByProviderAndProviderSubject(AuthProvider.LOCAL, "a@example.com"))
                .thenReturn(Optional.of(identity));
        when(passwords.matches("old-password", "old-hash")).thenReturn(true);
        service.changePassword(userEntity.getId(), "old-password", "new-password");
        assertThat(identity.getPasswordHash()).isEqualTo("hash");
        assertThat(userEntity.getTokenVersion()).isEqualTo(1);
        verify(refreshSessions).revokeUser(userEntity.getId(), now);
    }

    private AuthIdentityEntity localIdentity() {
        return new AuthIdentityEntity(
                UUID.randomUUID(),
                userEntity,
                AuthProvider.LOCAL,
                "a@example.com",
                "old-hash",
                now);
    }

    @Test
    void orchestratesRegistrationVerificationResendAndLogin() {
        var challenge = challenge();
        when(otp.issue(any(), any(), any(OtpDeliveryPort.class))).thenReturn(challenge);
        when(otp.resend(any(), any(), any(OtpDeliveryPort.class))).thenReturn(challenge);
        when(users.findByNormalizedEmail("a@example.com"))
                .thenReturn(Optional.empty(), Optional.of(userEntity), Optional.of(userEntity));

        service.register("A@EXAMPLE.COM", "password", " A ");
        verify(users).save(any(UserEntity.class));
        verify(identities).save(any(AuthIdentityEntity.class));

        when(otp.verify(any(), any(), any())).thenReturn(true);
        service.confirm("a@example.com", "123456");
        service.resend("a@example.com");
        when(authenticator.authenticate(any(), any(), any(), any())).thenReturn(user);
        service.login("a@example.com", "password", "fp");
        verify(refreshSessions).start(eq(user.id()), eq("fp"), any());
    }

    @Test
    void rotatesDurableRefreshStateAndRejectsInactiveAccount() {
        when(refreshSessions.rotate(eq("raw"), any(), any()))
                .thenReturn(new RefreshSessionService.Rotation(user.id(), refresh));
        when(users.findById(user.id())).thenReturn(Optional.of(userEntity));
        service.refresh("raw", "client");
        when(refreshSessions.logout(eq("raw"), any())).thenReturn(user.id());
        service.logout("raw");
        verify(refreshSessions).logout(eq("raw"), any());

        when(users.findById(user.id())).thenReturn(Optional.of(userEntity));
        service.logoutAll(user.id(), "raw");
        verify(refreshSessions).revokeAllOwnedBy(eq(user.id()), eq("raw"), any());
        assertThat(userEntity.getTokenVersion()).isEqualTo(1);

        UserEntity locked =
                UserEntity.create(
                        user.id(),
                        user.email(),
                        user.displayName(),
                        UserSystemRole.RESEARCHER,
                        UserStatus.SUSPENDED,
                        now);
        when(users.findById(user.id())).thenReturn(Optional.of(locked));
        assertThatThrownBy(() -> service.refresh("raw", "client"))
                .hasMessage("Invalid credentials");
        assertThatThrownBy(() -> service.logout(null))
                .hasMessage("Refresh token is required to log out");
    }

    @Test
    void createsOrReusesGoogleIdentityAndHidesDuplicateAccount() {
        when(googleIdentityVerifier.verify("new-token"))
                .thenReturn(
                        new GoogleIdentityVerifier.VerifiedGoogleIdentity("new", "a@example.com"));
        when(identities.findByProviderAndProviderSubject(AuthProvider.GOOGLE, "new"))
                .thenReturn(Optional.empty());
        when(users.findByNormalizedEmail("a@example.com"))
                .thenReturn(Optional.empty(), Optional.of(userEntity));
        service.google("new-token");

        AuthIdentityEntity existing =
                new AuthIdentityEntity(
                        UUID.randomUUID(), userEntity, AuthProvider.GOOGLE, "existing", null, now);
        when(identities.findByProviderAndProviderSubject(AuthProvider.GOOGLE, "existing"))
                .thenReturn(Optional.of(existing));
        when(googleIdentityVerifier.verify("existing-token"))
                .thenReturn(
                        new GoogleIdentityVerifier.VerifiedGoogleIdentity(
                                "existing", "a@example.com"));
        service.google("existing-token");

        assertThat(service.register("a@example.com", "password", "A").emailMasked())
                .isEqualTo("a***@example.com");
        when(otp.verify(any(), any(), any())).thenReturn(false);
        assertThatThrownBy(() -> service.confirm("a@example.com", "000000"))
                .hasMessage("Verification code is invalid or expired");
    }

    @Test
    void requiresLocalAuthenticationBeforeLinkingAValidGoogleIdentity() {
        when(googleIdentityVerifier.verify("unsafe-token"))
                .thenReturn(
                        new GoogleIdentityVerifier.VerifiedGoogleIdentity("new", "a@example.com"));
        when(identities.findByProviderAndProviderSubject(AuthProvider.GOOGLE, "new"))
                .thenReturn(Optional.empty());
        when(users.findByNormalizedEmail("a@example.com")).thenReturn(Optional.of(userEntity));
        when(identities.findByProviderAndProviderSubject(AuthProvider.LOCAL, "a@example.com"))
                .thenReturn(
                        Optional.of(
                                new AuthIdentityEntity(
                                        UUID.randomUUID(),
                                        userEntity,
                                        AuthProvider.LOCAL,
                                        "a@example.com",
                                        "hash",
                                        now)));
        assertThatThrownBy(() -> service.google("unsafe-token"))
                .isInstanceOf(ApiException.class)
                .extracting("status", "errorCode")
                .containsExactly(HttpStatus.CONFLICT, ErrorCode.GOOGLE_LINK_REQUIRED);
    }

    @Test
    void keepsNonLocalEmailCollisionsGeneric() {
        when(googleIdentityVerifier.verify("unsafe-token"))
                .thenReturn(
                        new GoogleIdentityVerifier.VerifiedGoogleIdentity("new", "a@example.com"));
        when(identities.findByProviderAndProviderSubject(AuthProvider.GOOGLE, "new"))
                .thenReturn(Optional.empty());
        when(users.findByNormalizedEmail("a@example.com")).thenReturn(Optional.of(userEntity));
        when(identities.findByProviderAndProviderSubject(AuthProvider.LOCAL, "a@example.com"))
                .thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.google("unsafe-token")).hasMessage("Invalid credentials");
    }

    @Test
    void coversGenericCredentialFailureBranches() {
        when(otp.verify(any(), any(), any())).thenReturn(true);
        when(users.findByNormalizedEmail("missing@example.com")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.confirm("missing@example.com", "123456"))
                .hasMessage("Invalid credentials");
        when(refreshSessions.rotate(any(), any(), any()))
                .thenThrow(new RefreshSessionService.InvalidRefreshTokenException());
        assertThatThrownBy(() -> service.refresh("bad", "client"))
                .hasMessage("Refresh token is invalid, expired, or revoked. Sign in again");
        assertThatThrownBy(() -> service.logout("  "))
                .hasMessage("Refresh token is required to log out");
        assertThatThrownBy(() -> service.login("invalid", "password", "fp"))
                .hasMessage("Invalid credentials");
    }

    private OtpChallengeService.Challenge challenge() {
        return new OtpChallengeService.Challenge(
                UUID.randomUUID(),
                "a***@example.com",
                OtpPurpose.REGISTRATION,
                now.plusSeconds(600),
                now.plusSeconds(60));
    }
}
