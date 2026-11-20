package com.scigraphrag.core.modules.identity.entity;

import com.scigraphrag.core.modules.identity.enums.UserStatus;
import com.scigraphrag.core.modules.identity.enums.UserSystemRole;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "users")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class UserEntity {

    @Id private UUID id;

    @Column(name = "normalized_email", nullable = false, unique = true, length = 320)
    private String normalizedEmail;

    @Column(name = "display_name", nullable = false, length = 200)
    private String displayName;

    @Enumerated(EnumType.STRING)
    @Column(name = "system_role", nullable = false, length = 32)
    private UserSystemRole systemRole;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private UserStatus status;

    @Column(name = "token_version", nullable = false)
    private int tokenVersion;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "soft_deleted_at")
    private Instant softDeletedAt;

    public static UserEntity create(
            UUID id,
            String normalizedEmail,
            String displayName,
            UserSystemRole systemRole,
            UserStatus status,
            Instant createdAt) {
        return new UserEntity(
                id,
                normalizedEmail,
                displayName,
                systemRole,
                status,
                0,
                createdAt,
                createdAt,
                null);
    }

    public void activate(Instant now) {
        this.status = UserStatus.ACTIVE;
        this.updatedAt = now;
    }

    public void updateDisplayName(String nextDisplayName, Instant now) {
        this.displayName = nextDisplayName;
        this.updatedAt = now;
    }

    public void changeStatus(UserStatus nextStatus, Instant now) {
        if (nextStatus == UserStatus.PENDING_VERIFICATION) {
            throw new IllegalArgumentException(
                    "Account cannot transition back to pending verification");
        }
        this.status = nextStatus;
        incrementTokenVersion(now);
    }

    public void softDelete(Instant now) {
        if (softDeletedAt != null) {
            throw new IllegalStateException("Account is already soft-deleted");
        }
        softDeletedAt = now;
        incrementTokenVersion(now);
    }

    public void restore(Instant now) {
        if (softDeletedAt == null) {
            throw new IllegalStateException("Account is not soft-deleted");
        }
        softDeletedAt = null;
        status = UserStatus.SUSPENDED;
        incrementTokenVersion(now);
    }

    public void revokeAllSessions(Instant now) {
        incrementTokenVersion(now);
    }

    private void incrementTokenVersion(Instant now) {
        tokenVersion++;
        updatedAt = now;
    }
}
