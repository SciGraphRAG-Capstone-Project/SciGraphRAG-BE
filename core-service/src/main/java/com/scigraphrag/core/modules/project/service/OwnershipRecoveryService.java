package com.scigraphrag.core.modules.project.service;

import com.scigraphrag.core.modules.project.enums.OwnershipRecoveryStatus;
import java.time.Instant;
import java.util.UUID;

/**
 * Internal recovery shell. No public HTTP operation is exposed until the Admin contract is added.
 */
public interface OwnershipRecoveryService {
    RecoveryView request(UUID requesterUserId, UUID projectId, String evidenceReference);

    RecoveryView approve(UUID administratorUserId, UUID recoveryCaseId);

    RecoveryView apply(UUID administratorUserId, UUID recoveryCaseId);

    RecoveryView cancel(UUID requesterUserId, UUID recoveryCaseId);

    record RecoveryView(
            UUID id,
            UUID projectId,
            UUID unavailableOwnerMemberId,
            UUID requestedByMemberId,
            String evidenceReference,
            OwnershipRecoveryStatus status,
            UUID approvedByAdminUserId,
            UUID appliedByAdminUserId,
            Instant createdAt,
            Instant expiresAt) {}
}
