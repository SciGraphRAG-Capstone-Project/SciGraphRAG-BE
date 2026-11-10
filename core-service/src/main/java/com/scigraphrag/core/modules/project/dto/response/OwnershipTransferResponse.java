package com.scigraphrag.core.modules.project.dto.response;

import com.scigraphrag.core.modules.project.enums.OwnershipTransferStatus;
import java.time.Instant;
import java.util.UUID;

public record OwnershipTransferResponse(
        UUID id,
        UUID projectId,
        UUID currentOwnerMemberId,
        UUID targetMemberId,
        OwnershipTransferStatus status,
        Instant createdAt,
        Instant acceptedAt) {}
