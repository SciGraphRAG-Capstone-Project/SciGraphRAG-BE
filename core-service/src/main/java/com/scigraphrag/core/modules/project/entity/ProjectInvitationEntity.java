package com.scigraphrag.core.modules.project.entity;

import com.fasterxml.jackson.databind.JsonNode;
import com.scigraphrag.core.modules.project.enums.InvitationStatus;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "project_invitations")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class ProjectInvitationEntity {
    @Id private UUID id;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(name = "invitee_user_id")
    private UUID inviteeUserId;

    @Column(name = "inviter_member_id")
    private UUID inviterMemberId;

    @Column(name = "invitee_email_snapshot", nullable = false, length = 320)
    private String inviteeEmailSnapshot;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private ProjectRole role;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "permission_override_json", columnDefinition = "jsonb")
    private JsonNode permissionOverrideJson;

    @Column(name = "invitation_token_hash", nullable = false, unique = true, length = 128)
    private String invitationTokenHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private InvitationStatus status;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "accepted_at")
    private Instant acceptedAt;

    public static ProjectInvitationEntity create(
            UUID id,
            UUID projectId,
            UUID inviteeUserId,
            UUID inviterMemberId,
            String inviteeEmailSnapshot,
            ProjectRole role,
            JsonNode permissionOverrideJson,
            String invitationTokenHash,
            Instant expiresAt,
            Instant createdAt) {
        return new ProjectInvitationEntity(
                id,
                projectId,
                inviteeUserId,
                inviterMemberId,
                inviteeEmailSnapshot,
                role,
                permissionOverrideJson,
                invitationTokenHash,
                InvitationStatus.PENDING,
                expiresAt,
                createdAt,
                null);
    }

    public void expire() {
        if (status == InvitationStatus.PENDING) status = InvitationStatus.EXPIRED;
    }

    public void revoke() {
        status = InvitationStatus.REVOKED;
    }

    public void decline() {
        status = InvitationStatus.DECLINED;
    }

    public void bindInvitee(UUID userId) {
        if (inviteeUserId == null) inviteeUserId = userId;
    }

    public void accept(Instant now) {
        status = InvitationStatus.ACCEPTED;
        acceptedAt = now;
    }
}
