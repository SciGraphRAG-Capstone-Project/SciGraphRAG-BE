package com.scigraphrag.core.modules.identity.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "auth_sessions")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class AuthSessionEntity {

    @Id private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private UserEntity user;

    @Column(name = "refresh_token_hash", nullable = false, unique = true, length = 128)
    private String refreshTokenHash;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "family_id", nullable = false)
    private UUID familyId;

    @Column(name = "parent_session_id")
    private UUID parentSessionId;

    @Column(name = "replaced_by_session_id")
    private UUID replacedBySessionId;

    @Column(name = "used_at")
    private Instant usedAt;

    @Column(name = "device_info", length = 500)
    private String deviceInfo;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public static AuthSessionEntity create(
            UUID id,
            UserEntity user,
            String refreshTokenHash,
            Instant expiresAt,
            UUID familyId,
            UUID parentSessionId,
            String deviceInfo,
            Instant createdAt) {
        return new AuthSessionEntity(
                id,
                user,
                refreshTokenHash,
                expiresAt,
                null,
                familyId,
                parentSessionId,
                null,
                null,
                deviceInfo,
                createdAt);
    }

    public void revoke(Instant now) {
        this.revokedAt = now;
    }

    public void rotateTo(UUID replacementId, Instant now) {
        this.usedAt = now;
        this.replacedBySessionId = replacementId;
    }
}
