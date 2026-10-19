package com.scigraphrag.core.modules.identity.service;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.identity.google.GoogleIdentityVerifier;
import com.scigraphrag.core.modules.identity.jwt.AccessTokenIssuer;
import com.scigraphrag.core.modules.identity.otp.OtpChallengeService;
import com.scigraphrag.core.modules.identity.otp.OtpDeliveryPort;
import com.scigraphrag.core.modules.identity.otp.OtpPurpose;
import com.scigraphrag.core.modules.identity.refresh.RefreshSessionService;
import com.scigraphrag.core.modules.identity.refresh.RefreshTokenService;
import com.scigraphrag.core.modules.identity.repository.AuthPersistenceRepository;
import com.scigraphrag.core.modules.identity.security.LocalCredentialAuthenticator;
import com.scigraphrag.core.modules.identity.security.PasswordCredentialService;
import java.time.Clock;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("prod")
@RequiredArgsConstructor
public class AuthApplicationService {
    private final AuthPersistenceRepository persistence;
    private final PasswordCredentialService passwords;
    private final LocalCredentialAuthenticator authenticator;
    private final OtpChallengeService otp;
    private final OtpDeliveryPort delivery;
    private final RefreshTokenService refreshTokens;
    private final RefreshSessionService refreshSessions;
    private final AccessTokenIssuer accessTokens;
    private final Clock clock = Clock.systemUTC();

    @Transactional
    public void register(String email, String password, String displayName) {
        String normalized = normalize(email);
        if (persistence.findByEmail(normalized) != null) throw authFailure();
        persistence.createLocal(
                normalized, displayName.trim(), passwords.encode(password), clock.instant());
        otp.issue(normalized, OtpPurpose.REGISTRATION, delivery);
    }

    @Transactional
    public void confirm(String email, String code) {
        String normalized = normalize(email);
        if (!otp.verify(normalized, OtpPurpose.REGISTRATION, code)) throw authFailure();
        AuthPersistenceRepository.UserRecord user = persistence.findByEmail(normalized);
        if (user == null) throw authFailure();
        persistence.activate(user.id(), clock.instant());
    }

    public void resend(String email) {
        String normalized = normalize(email);
        if (persistence.findByEmail(normalized) != null)
            otp.resend(normalized, OtpPurpose.REGISTRATION, delivery);
    }

    @Transactional
    public Session login(String email, String password, String fingerprint) {
        String normalized = normalize(email);
        AuthPersistenceRepository.UserRecord user =
                authenticator.authenticate(
                        normalized,
                        fingerprint,
                        password,
                        ignored ->
                                Optional.ofNullable(persistence.findByEmail(normalized))
                                        .filter(u -> "ACTIVE".equals(u.status()))
                                        .map(
                                                u ->
                                                        new LocalCredentialAuthenticator
                                                                .CredentialRecord<>(
                                                                u, findPassword(normalized))));
        return issue(user);
    }

    @Transactional
    public Session google(GoogleIdentityVerifier.VerifiedGoogleIdentity identity) {
        AuthPersistenceRepository.UserRecord user =
                persistence.findByGoogleSubject(identity.subject());
        if (user == null)
            user =
                    persistence.createGoogle(
                            identity.normalizedEmail(),
                            identity.normalizedEmail(),
                            identity.subject(),
                            clock.instant());
        return issue(user);
    }

    @Transactional
    public Session refresh(String rawToken) {
        try {
            java.util.UUID userId = refreshSessions.userId(rawToken);
            RefreshTokenService.IssuedRefreshToken replacement =
                    refreshSessions.rotate(rawToken, clock.instant());
            AuthPersistenceRepository.UserRecord user = persistence.findById(userId);
            if (user == null || !"ACTIVE".equals(user.status())) throw authFailure();
            persistence.saveSession(
                    userId, replacement.digest(), replacement.expiresAt(), clock.instant());
            return new Session(accessTokens.issue(userId, user.role()), replacement);
        } catch (RefreshSessionService.InvalidRefreshTokenException ex) {
            throw authFailure();
        }
    }

    public void logout(String rawToken) {
        if (rawToken != null && !rawToken.isBlank()) {
            refreshSessions.logout(rawToken);
            persistence.revokeSession(refreshTokens.digest(rawToken), clock.instant());
        }
    }

    private Session issue(AuthPersistenceRepository.UserRecord user) {
        RefreshTokenService.IssuedRefreshToken refresh =
                refreshSessions.start(user.id(), clock.instant());
        persistence.saveSession(user.id(), refresh.digest(), refresh.expiresAt(), clock.instant());
        return new Session(accessTokens.issue(user.id(), user.role()), refresh);
    }

    private String findPassword(String email) {
        return persistence.findLocalPassword(email);
    }

    private static String normalize(String email) {
        if (email == null || email.isBlank() || !email.contains("@")) throw authFailure();
        return email.trim().toLowerCase(java.util.Locale.ROOT);
    }

    private static ApiException authFailure() {
        return new ApiException(
                HttpStatus.UNAUTHORIZED, ErrorCode.INVALID_CREDENTIALS, "Invalid credentials");
    }

    public record Session(
            AccessTokenIssuer.IssuedAccessToken access,
            RefreshTokenService.IssuedRefreshToken refresh) {}
}
