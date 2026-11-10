package com.scigraphrag.core.modules.project.entity;

import com.scigraphrag.core.modules.project.enums.OwnershipRecoveryStatus;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "ownership_recovery_cases")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class OwnershipRecoveryCaseEntity {
    @Id private UUID id;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(name = "unavailable_owner_member_id", nullable = false)
    private UUID unavailableOwnerMemberId;

    @Column(name = "requested_by_member_id", nullable = false)
    private UUID requestedByMemberId;

    @Column(name = "evidence_reference", nullable = false, length = 500)
    private String evidenceReference;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private OwnershipRecoveryStatus status;

    @Column(name = "approved_by_admin_user_id")
    private UUID approvedByAdminUserId;

    @Column(name = "applied_by_admin_user_id")
    private UUID appliedByAdminUserId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "approved_at")
    private Instant approvedAt;

    @Column(name = "applied_at")
    private Instant appliedAt;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    public static OwnershipRecoveryCaseEntity create(
            UUID id,
            UUID projectId,
            UUID unavailableOwnerMemberId,
            UUID requestedByMemberId,
            String evidenceReference,
            Instant now) {
        return new OwnershipRecoveryCaseEntity(
                id,
                projectId,
                unavailableOwnerMemberId,
                requestedByMemberId,
                evidenceReference,
                OwnershipRecoveryStatus.REQUESTED,
                null,
                null,
                now,
                now.plusSeconds(7 * 24 * 60 * 60),
                null,
                null,
                null);
    }

    public void expireIfNeeded(Instant now) {
        if ((status == OwnershipRecoveryStatus.REQUESTED
                        || status == OwnershipRecoveryStatus.APPROVED)
                && !expiresAt.isAfter(now)) {
            status = OwnershipRecoveryStatus.EXPIRED;
        }
    }

    public void approve(UUID adminUserId, Instant now) {
        status = OwnershipRecoveryStatus.APPROVED;
        approvedByAdminUserId = adminUserId;
        approvedAt = now;
    }

    public void apply(UUID adminUserId, Instant now) {
        status = OwnershipRecoveryStatus.APPLIED;
        appliedByAdminUserId = adminUserId;
        appliedAt = now;
    }

    public void cancel(Instant now) {
        status = OwnershipRecoveryStatus.CANCELLED;
        cancelledAt = now;
    }
}
