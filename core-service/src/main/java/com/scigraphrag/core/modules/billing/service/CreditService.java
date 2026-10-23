package com.scigraphrag.core.modules.billing.service;

import com.scigraphrag.core.modules.billing.enums.ApiCreditLedgerEntryType;
import com.scigraphrag.core.modules.billing.enums.UsageStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface CreditService {
    WalletView getWallet(UUID userId);

    LedgerPage listLedger(UUID userId, int page, int size);

    LedgerEntryView grant(UUID userId, BigDecimal amount, UUID referenceId, String idempotencyKey);

    LedgerEntryView correct(
            UUID actorUserId,
            UUID userId,
            BigDecimal amount,
            UUID referenceId,
            String idempotencyKey,
            String reason);

    UsageView reserveUsage(UsageReservation reservation);

    UsageView settleUsage(UUID aiJobId, BigDecimal actualAmount, String idempotencyKey);

    UsageView releaseUsage(UUID aiJobId, String idempotencyKey);

    record UsageReservation(
            UUID aiJobId,
            UUID projectId,
            UUID fundingOwnerUserId,
            UUID initiatedByMemberId,
            UUID entitlementFeatureId,
            BigDecimal estimatedAmount,
            String idempotencyKey) {}

    record WalletView(
            UUID id, UUID userId, long availableBalance, long reservedBalance, Instant updatedAt) {}

    record LedgerEntryView(
            UUID id,
            ApiCreditLedgerEntryType entryType,
            long amount,
            long availableAfter,
            long reservedAfter,
            String referenceType,
            String referenceId,
            Instant createdAt) {}

    record PageView(int number, int size, long totalElements, int totalPages) {}

    record LedgerPage(List<LedgerEntryView> items, PageView page) {}

    record UsageView(
            UUID id,
            UUID aiJobId,
            UUID walletId,
            BigDecimal estimatedAmount,
            BigDecimal actualAmount,
            UsageStatus status) {}
}
