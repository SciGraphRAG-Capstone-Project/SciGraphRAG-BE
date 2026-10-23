package com.scigraphrag.core.modules.project.entity;

import com.scigraphrag.core.modules.project.enums.MemberStatus;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "project_members")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class ProjectMemberEntity {
    @Id private UUID id;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private ProjectRole role;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private MemberStatus status;

    @Column(name = "invitation_id")
    private UUID invitationId;

    @Column(name = "joined_at", nullable = false)
    private Instant joinedAt;

    @Column(name = "removed_at")
    private Instant removedAt;

    public static ProjectMemberEntity create(
            UUID id, UUID projectId, UUID userId, ProjectRole role, Instant now) {
        return create(id, projectId, userId, role, null, now);
    }

    public static ProjectMemberEntity create(
            UUID id,
            UUID projectId,
            UUID userId,
            ProjectRole role,
            UUID invitationId,
            Instant now) {
        return new ProjectMemberEntity(
                id, projectId, userId, role, MemberStatus.ACTIVE, invitationId, now, null);
    }

    public void reactivate(ProjectRole newRole, UUID sourceInvitationId, Instant now) {
        this.role = newRole;
        this.status = MemberStatus.ACTIVE;
        this.invitationId = sourceInvitationId;
        this.joinedAt = now;
        this.removedAt = null;
    }

    public void changeRole(ProjectRole newRole) {
        this.role = newRole;
    }

    public void remove(Instant now) {
        this.status = MemberStatus.REMOVED;
        this.removedAt = now;
    }
}
