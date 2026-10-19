package com.scigraphrag.core.modules.identity.refresh;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** Maintains refresh rotation lineage and fails closed on replay. */
@Service
public final class RefreshSessionService {

    private final RefreshTokenService tokens;
    private final Clock clock;
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();

    @Autowired
    public RefreshSessionService(RefreshTokenService tokens) {
        this(tokens, Clock.systemUTC());
    }

    RefreshSessionService(RefreshTokenService tokens, Clock clock) {
        this.tokens = tokens;
        this.clock = clock;
    }

    public RefreshTokenService.IssuedRefreshToken start(UUID userId, Instant now) {
        RefreshTokenService.IssuedRefreshToken issued = tokens.issue(now);
        sessions.put(
                issued.digest(),
                new Session(userId, UUID.randomUUID(), issued.expiresAt(), false, false));
        return issued;
    }

    public RefreshTokenService.IssuedRefreshToken rotate(String rawToken, Instant now) {
        String digest = tokens.digest(rawToken);
        Session current = sessions.get(digest);
        if (current == null
                || current.revoked()
                || current.used()
                || !current.expiresAt().isAfter(now)) {
            if (current != null) revokeFamily(current.family());
            throw new InvalidRefreshTokenException();
        }
        sessions.put(
                digest,
                new Session(current.userId(), current.family(), current.expiresAt(), true, false));
        RefreshTokenService.IssuedRefreshToken replacement = tokens.issue(now);
        sessions.put(
                replacement.digest(),
                new Session(
                        current.userId(), current.family(), replacement.expiresAt(), false, false));
        return replacement;
    }

    public UUID userId(String rawToken) {
        Session session = sessions.get(tokens.digest(rawToken));
        if (session == null || session.revoked()) throw new InvalidRefreshTokenException();
        return session.userId();
    }

    public void logout(String rawToken) {
        String digest = tokens.digest(rawToken);
        Session session = sessions.get(digest);
        if (session != null) {
            revokeFamily(session.family());
        }
    }

    public void revokeUser(UUID userId) {
        sessions.replaceAll(
                (digest, session) ->
                        session.userId().equals(userId)
                                ? new Session(
                                        session.userId(),
                                        session.family(),
                                        session.expiresAt(),
                                        session.used(),
                                        true)
                                : session);
    }

    private void revokeFamily(UUID family) {
        sessions.replaceAll(
                (digest, session) ->
                        session.family().equals(family)
                                ? new Session(
                                        session.userId(),
                                        session.family(),
                                        session.expiresAt(),
                                        session.used(),
                                        true)
                                : session);
    }

    private record Session(
            UUID userId, UUID family, Instant expiresAt, boolean used, boolean revoked) {}

    public static final class InvalidRefreshTokenException extends RuntimeException {
        public InvalidRefreshTokenException() {
            super("Invalid refresh credential");
        }
    }
}
