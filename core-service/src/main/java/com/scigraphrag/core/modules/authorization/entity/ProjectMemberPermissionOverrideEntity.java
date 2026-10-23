package com.scigraphrag.core.modules.authorization.entity;

import com.scigraphrag.core.modules.authorization.enums.PermissionEffect;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "project_member_permission_overrides")
@IdClass(ProjectMemberPermissionOverrideId.class)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
public class ProjectMemberPermissionOverrideEntity {
    @Id
    @Column(name = "project_member_id", nullable = false)
    private UUID projectMemberId;

    @Id
    @Column(name = "permission_id", nullable = false)
    private UUID permissionId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private PermissionEffect effect;

    @Column(nullable = false, length = 1000)
    private String reason;

    @Column(name = "granted_by_member_id", nullable = false)
    private UUID grantedByMemberId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
}
