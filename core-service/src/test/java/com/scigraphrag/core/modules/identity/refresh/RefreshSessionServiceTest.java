package com.scigraphrag.core.modules.identity.refresh;

import static com.scigraphrag.core.support.SecurityTestProperties.authPolicy;
import static com.scigraphrag.core.support.SecurityTestProperties.security;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.scigraphrag.core.modules.identity.entity.AuthSessionEntity;
import com.scigraphrag.core.modules.identity.entity.UserEntity;
import com.scigraphrag.core.modules.identity.enums.UserStatus;
import com.scigraphrag.core.modules.identity.enums.UserSystemRole;
import com.scigraphrag.core.modules.identity.repository.AuthSessionJpaRepository;
import com.scigraphrag.core.modules.identity.repository.UserJpaRepository;
import com.scigraphrag.core.modules.identity.security.AuthenticationAttemptGuard;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RefreshSessionServiceTest {
    private final Instant now = Instant.parse("2026-10-18T00:00:00Z");
    private RefreshTokenService tokens;
    private AuthSessionJpaRepository sessions;
    private UserJpaRepository users;
    private AuthenticationAttemptGuard attempts;
    private RefreshSessionService service;
    private UserEntity user;

    @BeforeEach
    void setUp() {
        tokens = new RefreshTokenService(security(), authPolicy());
        sessions = mock(AuthSessionJpaRepository.class);
        users = mock(UserJpaRepository.class);
        attempts = mock(AuthenticationAttemptGuard.class);
        when(attempts.allow(any(), any())).thenReturn(true);
        service = new RefreshSessionService(tokens, sessions, users, attempts);
        user =
                UserEntity.create(
                        UUID.randomUUID(),
                        "a@example.com",
                        "A",
                        UserSystemRole.RESEARCHER,
                        UserStatus.ACTIVE,
                        now);
        when(users.getReferenceById(user.getId())).thenReturn(user);
    }

    @Test
    void persistsNewSessionAndRotatesWithSameFamily() {
        RefreshTokenService.IssuedRefreshToken first = service.start(user.getId(), "device", now);
        verify(sessions).save(argThat(s -> s.getRefreshTokenHash().equals(first.digest())));

        UUID currentId = UUID.randomUUID();
        UUID familyId = UUID.randomUUID();
        AuthSessionEntity current =
                AuthSessionEntity.create(
                        currentId,
                        user,
                        tokens.digest("raw"),
                        now.plusSeconds(600),
                        familyId,
                        null,
                        "device",
                        now);
        when(sessions.findByDigestForUpdate(tokens.digest("raw"))).thenReturn(Optional.of(current));

        RefreshSessionService.Rotation rotation = service.rotate("raw", "next-device", now);
        assertThat(rotation.userId()).isEqualTo(user.getId());
        assertThat(current.getUsedAt()).isEqualTo(now);
        verify(sessions, atLeastOnce())
                .save(
                        argThat(
                                replacement ->
                                        familyId.equals(replacement.getFamilyId())
                                                && currentId.equals(
                                                        replacement.getParentSessionId())));
    }

    @Test
    void reuseRevokesFamilyAndUnknownCredentialFailsClosed() {
        UUID familyId = UUID.randomUUID();
        AuthSessionEntity used =
                AuthSessionEntity.create(
                        UUID.randomUUID(),
                        user,
                        tokens.digest("used"),
                        now.plusSeconds(600),
                        familyId,
                        null,
                        null,
                        now);
        used.rotateTo(UUID.randomUUID(), now);
        when(sessions.findByDigestForUpdate(tokens.digest("used"))).thenReturn(Optional.of(used));

        assertThatThrownBy(() -> service.rotate("used", null, now))
                .isInstanceOf(RefreshSessionService.InvalidRefreshTokenException.class);
        verify(sessions).revokeFamily(familyId, now);
        verify(attempts).recordFailure("refresh", null);
        assertThatThrownBy(() -> service.logout("unknown", now))
                .isInstanceOf(RefreshSessionService.InvalidRefreshTokenException.class);
    }

    @Test
    void boundsRefreshBruteForceByClientFingerprint() {
        when(attempts.allow("refresh", "client")).thenReturn(false);

        assertThatThrownBy(() -> service.rotate("unknown", "client", now))
                .isInstanceOf(RefreshSessionService.InvalidRefreshTokenException.class);
        verify(attempts).recordFailure("refresh", "client");
        verifyNoInteractions(sessions);
    }

    @Test
    void logoutAllRequiresCookieOwnedByBearerAccount() {
        AuthSessionEntity current =
                AuthSessionEntity.create(
                        UUID.randomUUID(),
                        user,
                        tokens.digest("raw"),
                        now.plusSeconds(600),
                        UUID.randomUUID(),
                        null,
                        null,
                        now);
        when(sessions.findByDigestForUpdate(tokens.digest("raw"))).thenReturn(Optional.of(current));

        service.revokeAllOwnedBy(user.getId(), "raw", now);
        verify(sessions).revokeUser(user.getId(), now);

        assertThatThrownBy(() -> service.revokeAllOwnedBy(UUID.randomUUID(), "raw", now))
                .isInstanceOf(RefreshSessionService.InvalidRefreshTokenException.class);
    }
}
