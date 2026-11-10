package com.scigraphrag.core.modules.identity.refresh;

import com.scigraphrag.core.modules.identity.entity.AuthSessionEntity;
import com.scigraphrag.core.modules.identity.entity.UserEntity;
import com.scigraphrag.core.modules.identity.repository.AuthSessionJpaRepository;
import com.scigraphrag.core.modules.identity.repository.UserJpaRepository;
import com.scigraphrag.core.modules.identity.security.AuthenticationAttemptGuard;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Maintains durable refresh rotation lineage and fails closed on replay. */
@Service
@RequiredArgsConstructor
public class RefreshSessionService {
    private final RefreshTokenService tokens;
    private final AuthSessionJpaRepository sessions;
    private final UserJpaRepository users;
    private final AuthenticationAttemptGuard attempts;

    @Transactional
    public RefreshTokenService.IssuedRefreshToken start(
            UUID userId, String deviceInfo, Instant now) {
        RefreshTokenService.IssuedRefreshToken issued = tokens.issue(now);
        UUID sessionId = UUID.randomUUID();
        UserEntity user = users.getReferenceById(userId);
        sessions.save(
                AuthSessionEntity.create(
                        sessionId,
                        user,
                        issued.digest(),
                        issued.expiresAt(),
                        sessionId,
                        null,
                        boundedDeviceInfo(deviceInfo),
                        now));
        return issued;
    }

    @Transactional(noRollbackFor = InvalidRefreshTokenException.class)
    public Rotation rotate(String rawToken, String deviceInfo, Instant now) {
        String attemptIdentity = "refresh";
        if (!attempts.allow(attemptIdentity, deviceInfo)) {
            attempts.recordFailure(attemptIdentity, deviceInfo);
            throw new InvalidRefreshTokenException();
        }
        try {
            String digest = digest(rawToken);
            AuthSessionEntity current =
                    sessions.findByDigestForUpdate(digest)
                            .orElseThrow(InvalidRefreshTokenException::new);
            if (current.getRevokedAt() != null
                    || current.getUsedAt() != null
                    || !current.getExpiresAt().isAfter(now)) {
                sessions.revokeFamily(current.getFamilyId(), now);
                throw new InvalidRefreshTokenException();
            }

            RefreshTokenService.IssuedRefreshToken issued = tokens.issue(now);
            UUID replacementId = UUID.randomUUID();
            current.rotateTo(replacementId, now);
            sessions.save(
                    AuthSessionEntity.create(
                            replacementId,
                            current.getUser(),
                            issued.digest(),
                            issued.expiresAt(),
                            current.getFamilyId(),
                            current.getId(),
                            boundedDeviceInfo(deviceInfo),
                            now));
            attempts.recordSuccess(attemptIdentity, deviceInfo);
            return new Rotation(current.getUser().getId(), issued);
        } catch (InvalidRefreshTokenException exception) {
            attempts.recordFailure(attemptIdentity, deviceInfo);
            throw exception;
        }
    }

    @Transactional
    public UUID logout(String rawToken, Instant now) {
        AuthSessionEntity current =
                sessions.findByDigestForUpdate(digest(rawToken))
                        .orElseThrow(InvalidRefreshTokenException::new);
        sessions.revokeFamily(current.getFamilyId(), now);
        return current.getUser().getId();
    }

    @Transactional
    public void revokeAllOwnedBy(UUID userId, String rawToken, Instant now) {
        AuthSessionEntity current =
                sessions.findByDigestForUpdate(digest(rawToken))
                        .orElseThrow(InvalidRefreshTokenException::new);
        if (!current.getUser().getId().equals(userId)
                || current.getRevokedAt() != null
                || !current.getExpiresAt().isAfter(now)) {
            throw new InvalidRefreshTokenException();
        }
        sessions.revokeUser(userId, now);
    }

    @Transactional
    public void revokeUser(UUID userId, Instant now) {
        sessions.revokeUser(userId, now);
    }

    private String digest(String rawToken) {
        try {
            return tokens.digest(rawToken);
        } catch (IllegalArgumentException exception) {
            throw new InvalidRefreshTokenException();
        }
    }

    private static String boundedDeviceInfo(String value) {
        if (value == null || value.isBlank()) return null;
        String trimmed = value.trim();
        return trimmed.length() <= 500 ? trimmed : trimmed.substring(0, 500);
    }

    public record Rotation(UUID userId, RefreshTokenService.IssuedRefreshToken refreshToken) {}

    public static final class InvalidRefreshTokenException extends RuntimeException {
        public InvalidRefreshTokenException() {
            super("Invalid refresh credential");
        }
    }
}
