package com.scigraphrag.core.modules.project.entity;

import com.scigraphrag.core.modules.project.enums.OwnershipTransferStatus;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "project_ownership_transfers")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class ProjectOwnershipTransferEntity {
    @Id private UUID id;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(name = "current_owner_member_id", nullable = false)
    private UUID currentOwnerMemberId;

    @Column(name = "target_member_id", nullable = false)
    private UUID targetMemberId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private OwnershipTransferStatus status;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "accepted_at")
    private Instant acceptedAt;

    public static ProjectOwnershipTransferEntity create(
            UUID id, UUID projectId, UUID currentOwnerMemberId, UUID targetMemberId, Instant now) {
        return new ProjectOwnershipTransferEntity(
                id,
                projectId,
                currentOwnerMemberId,
                targetMemberId,
                OwnershipTransferStatus.PENDING_ACCEPTANCE,
                now,
                null);
    }

    public void accept(Instant now) {
        status = OwnershipTransferStatus.ACCEPTED;
        acceptedAt = now;
    }

    public void decline() {
        status = OwnershipTransferStatus.DECLINED;
    }

    public void cancel() {
        status = OwnershipTransferStatus.CANCELLED;
    }
}
