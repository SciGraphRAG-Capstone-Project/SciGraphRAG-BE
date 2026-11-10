package com.scigraphrag.core.modules.project.service;

import com.scigraphrag.core.modules.project.enums.OwnershipTransferStatus;
import java.time.Instant;
import java.util.UUID;

public interface OwnershipTransferService {
    TransferView create(UUID actorUserId, UUID projectId, UUID targetMemberId);

    TransferView accept(UUID actorUserId, UUID transferId);

    record TransferView(
            UUID id,
            UUID projectId,
            UUID currentOwnerMemberId,
            UUID targetMemberId,
            OwnershipTransferStatus status,
            Instant createdAt,
            Instant acceptedAt) {}
}
