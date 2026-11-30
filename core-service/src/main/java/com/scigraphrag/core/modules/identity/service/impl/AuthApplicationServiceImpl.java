package com.scigraphrag.core.modules.identity.service.impl;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.config.security.AuthPolicyProperties;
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
import com.scigraphrag.core.modules.identity.service.AuthApplicationService;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AuthApplicationServiceImpl implements AuthApplicationService {
    private final UserJpaRepository users;
    private final AuthIdentityJpaRepository identities;
    private final PasswordCredentialService passwords;
    private final LocalCredentialAuthenticator authenticator;
    private final OtpChallengeService otp;
    private final OtpDeliveryPort delivery;
    private final RefreshSessionService refreshSessions;
    private final AccessTokenIssuer accessTokens;
    private final GoogleIdentityVerifier googleIdentityVerifier;
    private final AuthPolicyProperties properties;
    private final Clock clock;
    private final AuditService audit;

    @Override
    @Transactional
    public OtpChallenge register(String email, String password, String displayName) {
        String normalized = normalize(email);
        if (users.findByNormalizedEmail(normalized).isPresent()) {
            return syntheticChallenge(normalized);
        }
        Instant now = clock.instant();
        UserEntity user =
                users.save(
                        UserEntity.create(
                                UUID.randomUUID(),
                                normalized,
                                displayName.trim(),
                                UserSystemRole.RESEARCHER,
                                UserStatus.PENDING_VERIFICATION,
                                now));
        identities.save(
                new AuthIdentityEntity(
                        UUID.randomUUID(),
                        user,
                        AuthProvider.LOCAL,
                        normalized,
                        passwords.encode(password),
                        now));
        return toOtpChallenge(otp.issue(normalized, OtpPurpose.REGISTRATION, delivery));
    }

    @Override
    @Transactional
    public AuthenticatedUser confirm(String email, String code) {
        String normalized = normalize(email);
        if (!otp.verify(normalized, OtpPurpose.REGISTRATION, code)) {
            throw new ApiException(
                    HttpStatus.UNAUTHORIZED,
                    ErrorCode.INVALID_CREDENTIALS,
                    "Verification code is invalid or expired");
        }
        UserEntity user =
                users.findByNormalizedEmail(normalized)
                        .orElseThrow(AuthApplicationServiceImpl::authFailure);
        if (user.getSoftDeletedAt() != null) throw authFailure();
        user.activate(clock.instant());
        return toAuthenticatedUser(user);
    }

    @Override
    public OtpChallenge resend(String email) {
        String normalized = normalize(email);
        if (users.findByNormalizedEmail(normalized).isPresent()) {
            return toOtpChallenge(otp.resend(normalized, OtpPurpose.REGISTRATION, delivery));
        }
        return syntheticChallenge(normalized);
    }

    @Override
    @Transactional
    public Session login(String email, String password, String fingerprint) {
        String normalized = normalize(email);
        AuthenticatedUser user =
                authenticator.authenticate(
                        normalized, fingerprint, password, ignored -> localCredential(normalized));
        return issue(user, fingerprint);
    }

    @Override
    @Transactional
    public Session google(String rawIdToken) {
        GoogleIdentityVerifier.VerifiedGoogleIdentity identity =
                googleIdentityVerifier.verify(rawIdToken);
        Optional<UserEntity> existing =
                identities
                        .findByProviderAndProviderSubject(AuthProvider.GOOGLE, identity.subject())
                        .map(AuthIdentityEntity::getUser);
        UserEntity user;
        if (existing.isPresent()) {
            user = existing.orElseThrow();
        } else {
            // Linking by email alone would let a new external subject take over an account.
            Optional<UserEntity> sameEmail =
                    users.findByNormalizedEmail(identity.normalizedEmail());
            if (sameEmail.isPresent()) {
                UserEntity localAccount = sameEmail.orElseThrow();
                boolean hasLocalCredential =
                        identities
                                .findByProviderAndProviderSubject(
                                        AuthProvider.LOCAL, identity.normalizedEmail())
                                .filter(
                                        value ->
                                                value.getUser()
                                                        .getId()
                                                        .equals(localAccount.getId()))
                                .isPresent();
                boolean hasAnotherGoogleIdentity =
                        identities.existsByUserIdAndProvider(
                                localAccount.getId(), AuthProvider.GOOGLE);
                if (isActiveAccount(localAccount)
                        && hasLocalCredential
                        && !hasAnotherGoogleIdentity) {
                    throw new ApiException(
                            HttpStatus.CONFLICT,
                            ErrorCode.GOOGLE_LINK_REQUIRED,
                            "Sign in with your existing account to link Google");
                }
                throw authFailure();
            }
            Instant now = clock.instant();
            user =
                    users.save(
                            UserEntity.create(
                                    UUID.randomUUID(),
                                    identity.normalizedEmail(),
                                    identity.normalizedEmail(),
                                    UserSystemRole.RESEARCHER,
                                    UserStatus.ACTIVE,
                                    now));
            identities.save(
                    new AuthIdentityEntity(
                            UUID.randomUUID(),
                            user,
                            AuthProvider.GOOGLE,
                            identity.subject(),
                            null,
                            now));
        }
        if (!isActiveAccount(user)) throw authFailure();
        return issue(toAuthenticatedUser(user), "google");
    }

    @Override
    public Session refresh(String rawToken, String fingerprint) {
        try {
            RefreshSessionService.Rotation rotation =
                    refreshSessions.rotate(rawToken, fingerprint, clock.instant());
            AuthenticatedUser user =
                    users.findById(rotation.userId())
                            .filter(this::isActiveAccount)
                            .map(this::toAuthenticatedUser)
                            .orElseThrow(AuthApplicationServiceImpl::authFailure);
            Session session =
                    toSession(
                            accessTokens.issue(user.id(), user.role(), user.tokenVersion()),
                            rotation.refreshToken(),
                            user);
            audit.record(user.id(), null, null, "AUTH_SESSION_ROTATED", "USER", user.id(), null);
            return session;
        } catch (RefreshSessionService.InvalidRefreshTokenException exception) {
            throw new ApiException(
                    HttpStatus.UNAUTHORIZED,
                    ErrorCode.INVALID_CREDENTIALS,
                    "Refresh token is invalid, expired, or revoked. Sign in again");
        }
    }

    @Override
    public void logout(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new ApiException(
                    HttpStatus.UNAUTHORIZED,
                    ErrorCode.INVALID_CREDENTIALS,
                    "Refresh token is required to log out");
        }
        UUID userId;
        try {
            userId = refreshSessions.logout(rawToken, clock.instant());
        } catch (RefreshSessionService.InvalidRefreshTokenException exception) {
            throw new ApiException(
                    HttpStatus.UNAUTHORIZED,
                    ErrorCode.INVALID_CREDENTIALS,
                    "Refresh token is invalid, expired, or already revoked");
        }
        audit.record(userId, null, null, "AUTH_SESSION_LOGGED_OUT", "USER", userId, null);
    }

    @Override
    @Transactional
    public void logoutAll(UUID userId, String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new ApiException(
                    HttpStatus.UNAUTHORIZED,
                    ErrorCode.INVALID_CREDENTIALS,
                    "Refresh token is required to log out all sessions");
        }
        Instant now = clock.instant();
        UserEntity user =
                users.findById(userId)
                        .filter(this::isActiveAccount)
                        .orElseThrow(AuthApplicationServiceImpl::authFailure);
        try {
            refreshSessions.revokeAllOwnedBy(userId, rawToken, now);
        } catch (RefreshSessionService.InvalidRefreshTokenException exception) {
            throw new ApiException(
                    HttpStatus.UNAUTHORIZED,
                    ErrorCode.INVALID_CREDENTIALS,
                    "Refresh token is invalid or does not belong to this account");
        }
        user.revokeAllSessions(now);
        audit.record(userId, null, null, "AUTH_ALL_SESSIONS_REVOKED", "USER", userId, null);
    }

    @Override
    @Transactional
    public void requestPasswordReset(String email) {
        String normalized = normalize(email);
        users.findByNormalizedEmail(normalized)
                .filter(this::isActiveAccount)
                .filter(
                        user ->
                                localIdentity(normalized)
                                        .filter(
                                                identity ->
                                                        identity.getUser()
                                                                .getId()
                                                                .equals(user.getId()))
                                        .isPresent())
                .ifPresent(user -> otp.resend(normalized, OtpPurpose.PASSWORD_RESET, delivery));
    }

    @Override
    @Transactional(noRollbackFor = ApiException.class)
    public void confirmPasswordReset(String email, String code, String newPassword) {
        String normalized = normalize(email);
        if (!otp.verify(normalized, OtpPurpose.PASSWORD_RESET, code)) {
            throw new ApiException(
                    HttpStatus.UNAUTHORIZED,
                    ErrorCode.INVALID_CREDENTIALS,
                    "Password reset code is invalid or expired");
        }
        UserEntity user =
                users.findByNormalizedEmail(normalized)
                        .filter(this::isActiveAccount)
                        .orElseThrow(AuthApplicationServiceImpl::authFailure);
        AuthIdentityEntity identity =
                localIdentity(normalized)
                        .filter(value -> value.getUser().getId().equals(user.getId()))
                        .orElseThrow(AuthApplicationServiceImpl::authFailure);
        identity.changePasswordHash(passwords.encode(newPassword));
        revokePasswordSessions(user);
        audit.record(user.getId(), null, null, "AUTH_PASSWORD_RESET", "USER", user.getId(), null);
    }

    @Override
    @Transactional
    public void changePassword(UUID userId, String currentPassword, String newPassword) {
        UserEntity user =
                users.findById(userId)
                        .filter(this::isActiveAccount)
                        .orElseThrow(AuthApplicationServiceImpl::authFailure);
        AuthIdentityEntity identity =
                localIdentity(user.getNormalizedEmail())
                        .filter(value -> value.getUser().getId().equals(userId))
                        .orElseThrow(AuthApplicationServiceImpl::authFailure);
        if (!passwords.matches(currentPassword, identity.getPasswordHash())) {
            throw new ApiException(
                    HttpStatus.UNAUTHORIZED,
                    ErrorCode.INVALID_CREDENTIALS,
                    "Current password is incorrect");
        }
        identity.changePasswordHash(passwords.encode(newPassword));
        revokePasswordSessions(user);
        audit.record(userId, null, null, "AUTH_PASSWORD_CHANGED", "USER", userId, null);
    }

    private Optional<AuthIdentityEntity> localIdentity(String email) {
        return identities.findByProviderAndProviderSubject(AuthProvider.LOCAL, email);
    }

    private void revokePasswordSessions(UserEntity user) {
        Instant now = clock.instant();
        refreshSessions.revokeUser(user.getId(), now);
        user.revokeAllSessions(now);
    }

    private Optional<LocalCredentialAuthenticator.CredentialRecord<AuthenticatedUser>>
            localCredential(String normalizedEmail) {
        Optional<UserEntity> user =
                users.findByNormalizedEmail(normalizedEmail).filter(this::isActiveAccount);
        if (user.isEmpty()) return Optional.empty();
        return identities
                .findByProviderAndProviderSubject(AuthProvider.LOCAL, normalizedEmail)
                .map(
                        identity ->
                                new LocalCredentialAuthenticator.CredentialRecord<>(
                                        toAuthenticatedUser(user.orElseThrow()),
                                        identity.getPasswordHash()));
    }

    private Session issue(AuthenticatedUser user, String deviceInfo) {
        RefreshTokenService.IssuedRefreshToken refresh =
                refreshSessions.start(user.id(), deviceInfo, clock.instant());
        Session session =
                toSession(
                        accessTokens.issue(user.id(), user.role(), user.tokenVersion()),
                        refresh,
                        user);
        audit.record(user.id(), null, null, "AUTH_SESSION_CREATED", "USER", user.id(), null);
        return session;
    }

    private boolean isActiveAccount(UserEntity user) {
        return user.getStatus() == UserStatus.ACTIVE && user.getSoftDeletedAt() == null;
    }

    private AuthenticatedUser toAuthenticatedUser(UserEntity user) {
        return new AuthenticatedUser(
                user.getId(),
                user.getNormalizedEmail(),
                user.getDisplayName(),
                user.getSystemRole().name(),
                user.getStatus().name(),
                user.getTokenVersion(),
                user.getCreatedAt(),
                user.getUpdatedAt());
    }

    private static String normalize(String email) {
        if (email == null || email.isBlank() || !email.contains("@")) throw authFailure();
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private static ApiException authFailure() {
        return new ApiException(
                HttpStatus.UNAUTHORIZED, ErrorCode.INVALID_CREDENTIALS, "Invalid credentials");
    }

    private OtpChallenge syntheticChallenge(String normalizedEmail) {
        Instant now = clock.instant();
        return new OtpChallenge(
                UUID.randomUUID(),
                normalizedEmail.substring(0, 1)
                        + "***"
                        + normalizedEmail.substring(normalizedEmail.indexOf('@')),
                "REGISTER",
                now.plus(properties.otpLifetime()),
                now.plus(properties.otpResendCooldown()));
    }

    private static OtpChallenge toOtpChallenge(OtpChallengeService.Challenge challenge) {
        String purpose =
                switch (challenge.purpose()) {
                    case REGISTRATION -> "REGISTER";
                    case LOGIN, EMAIL_CHANGE -> "VERIFY_EMAIL";
                    case PASSWORD_RESET -> "PASSWORD_RESET";
                };
        return new OtpChallenge(
                challenge.id(),
                challenge.emailMasked(),
                purpose,
                challenge.expiresAt(),
                challenge.resendAvailableAt());
    }

    private static Session toSession(
            AccessTokenIssuer.IssuedAccessToken access,
            RefreshTokenService.IssuedRefreshToken refresh,
            AuthenticatedUser user) {
        return new Session(
                access.value(),
                access.expiresInSeconds(),
                refresh.rawValue(),
                refresh.expiresAt(),
                user);
    }
}
