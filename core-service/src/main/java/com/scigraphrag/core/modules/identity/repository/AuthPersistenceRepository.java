package com.scigraphrag.core.modules.identity.repository;

import com.scigraphrag.core.modules.identity.entity.AuthIdentityEntity;
import com.scigraphrag.core.modules.identity.entity.AuthSessionEntity;
import com.scigraphrag.core.modules.identity.entity.UserEntity;
import com.scigraphrag.core.modules.identity.enums.AuthProvider;
import com.scigraphrag.core.modules.identity.enums.UserStatus;
import com.scigraphrag.core.modules.identity.enums.UserSystemRole;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Persistence-only boundary. It exposes auth records without leaking JPA entities to services. */
@Repository
@RequiredArgsConstructor
public class AuthPersistenceRepository {

    private final UserJpaRepository users;
    private final AuthIdentityJpaRepository identities;
    private final AuthSessionJpaRepository sessions;

    @Transactional(readOnly = true)
    public UserRecord findByEmail(String email) {
        return users.findByNormalizedEmail(email).map(this::toRecord).orElse(null);
    }

    @Transactional(readOnly = true)
    public UserRecord findByGoogleSubject(String subject) {
        return identities
                .findByProviderAndProviderSubject(AuthProvider.GOOGLE, subject)
                .map(AuthIdentityEntity::getUser)
                .map(this::toRecord)
                .orElse(null);
    }

    @Transactional(readOnly = true)
    public UserRecord findById(UUID id) {
        return users.findById(id).map(this::toRecord).orElse(null);
    }

    @Transactional(readOnly = true)
    public String findLocalPassword(String email) {
        return identities
                .findByProviderAndProviderSubject(AuthProvider.LOCAL, email)
                .map(AuthIdentityEntity::getPasswordHash)
                .orElse(null);
    }

    @Transactional
    public UserRecord createLocal(
            String email, String displayName, String passwordHash, Instant now) {
        UserEntity user =
                users.save(
                        new UserEntity(
                                UUID.randomUUID(),
                                email,
                                displayName,
                                UserSystemRole.RESEARCHER,
                                UserStatus.PENDING_VERIFICATION,
                                now));
        identities.save(
                new AuthIdentityEntity(
                        UUID.randomUUID(), user, AuthProvider.LOCAL, email, passwordHash, now));
        return toRecord(user);
    }

    @Transactional
    public UserRecord createGoogle(String email, String displayName, String subject, Instant now) {
        UserEntity user =
                users.save(
                        new UserEntity(
                                UUID.randomUUID(),
                                email,
                                displayName,
                                UserSystemRole.RESEARCHER,
                                UserStatus.ACTIVE,
                                now));
        identities.save(
                new AuthIdentityEntity(
                        UUID.randomUUID(), user, AuthProvider.GOOGLE, subject, null, now));
        return toRecord(user);
    }

    @Transactional
    public void activate(UUID userId, Instant now) {
        users.findById(userId).ifPresent(user -> user.activate(now));
    }

    @Transactional
    public void saveSession(UUID userId, String digest, Instant expiresAt, Instant now) {
        UserEntity user = users.getReferenceById(userId);
        sessions.save(new AuthSessionEntity(UUID.randomUUID(), user, digest, expiresAt, now));
    }

    @Transactional
    public void revokeSession(String digest, Instant now) {
        sessions.revokeByDigest(digest, now);
    }

    private UserRecord toRecord(UserEntity user) {
        return new UserRecord(
                user.getId(),
                user.getNormalizedEmail(),
                user.getDisplayName(),
                user.getSystemRole().name(),
                user.getStatus().name(),
                user.getTokenVersion());
    }

    public record UserRecord(
            UUID id,
            String email,
            String displayName,
            String role,
            String status,
            int tokenVersion) {}
}
