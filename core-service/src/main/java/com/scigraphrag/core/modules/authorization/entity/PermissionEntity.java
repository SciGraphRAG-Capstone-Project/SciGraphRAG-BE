package com.scigraphrag.core.modules.authorization.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "permissions")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PermissionEntity {
    @Id private UUID id;

    @Column(nullable = false, unique = true, length = 120)
    private String code;

    @Column(nullable = false, length = 200)
    private String name;

    private String description;

    @Column(name = "resource_scope", nullable = false, length = 80)
    private String resourceScope;

    @Column(nullable = false)
    private boolean active;

    @Column(name = "protected_permission", nullable = false)
    private boolean protectedPermission;

    @Column(nullable = false)
    private boolean customizable;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
}
