package com.scigraphrag.core.modules.billing.dto.response;

import java.time.Instant;
import java.util.UUID;

public record CreditWalletResponse(
        UUID id, UUID userId, long availableBalance, long reservedBalance, Instant updatedAt) {}
