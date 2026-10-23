package com.scigraphrag.core.modules.authorization.entity;

import com.scigraphrag.core.modules.authorization.enums.PermissionEffect;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "project_role_permissions")
@IdClass(ProjectRolePermissionId.class)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ProjectRolePermissionEntity {
    @Id
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private ProjectRole role;

    @Id
    @Column(name = "permission_id", nullable = false)
    private UUID permissionId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private PermissionEffect effect;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
}
