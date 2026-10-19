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
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "users")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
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

    public UserEntity(
            UUID id,
            String normalizedEmail,
            String displayName,
            UserSystemRole systemRole,
            UserStatus status,
            Instant createdAt) {
        this.id = id;
        this.normalizedEmail = normalizedEmail;
        this.displayName = displayName;
        this.systemRole = systemRole;
        this.status = status;
        this.tokenVersion = 0;
        this.createdAt = createdAt;
        this.updatedAt = createdAt;
    }

    public void activate(Instant now) {
        this.status = UserStatus.ACTIVE;
        this.updatedAt = now;
    }
}
