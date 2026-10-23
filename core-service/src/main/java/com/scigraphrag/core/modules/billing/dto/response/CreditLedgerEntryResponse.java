package com.scigraphrag.core.modules.billing.dto.response;

import com.scigraphrag.core.modules.billing.enums.ApiCreditLedgerEntryType;
import java.time.Instant;
import java.util.UUID;

public record CreditLedgerEntryResponse(
        UUID id,
        ApiCreditLedgerEntryType entryType,
        long amount,
        long availableAfter,
        long reservedAfter,
        String referenceType,
        String referenceId,
        Instant createdAt) {}
