package com.scigraphrag.core.modules.billing.service.impl;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.billing.entity.CreditLedgerEntity;
import com.scigraphrag.core.modules.billing.entity.CreditWalletEntity;
import com.scigraphrag.core.modules.billing.entity.UsageEventEntity;
import com.scigraphrag.core.modules.billing.enums.ApiCreditLedgerEntryType;
import com.scigraphrag.core.modules.billing.enums.CreditLedgerEntryType;
import com.scigraphrag.core.modules.billing.enums.UsageStatus;
import com.scigraphrag.core.modules.billing.repository.CreditLedgerJpaRepository;
import com.scigraphrag.core.modules.billing.repository.CreditWalletJpaRepository;
import com.scigraphrag.core.modules.billing.repository.UsageEventJpaRepository;
import com.scigraphrag.core.modules.billing.service.CreditService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class CreditServiceImpl implements CreditService {
    private final CreditWalletJpaRepository wallets;
    private final CreditLedgerJpaRepository ledger;
    private final UsageEventJpaRepository usageEvents;
    private final AuditService audit;
    private final Clock clock;

    @Override
    @Transactional
    public WalletView getWallet(UUID userId) {
        return walletView(lockWallet(userId));
    }

    @Override
    @Transactional
    public LedgerPage listLedger(UUID userId, int page, int size) {
        CreditWalletEntity wallet = lockWallet(userId);
        var result =
                ledger.findAllByWalletIdOrderByCreatedAtDesc(
                        wallet.getId(), PageRequest.of(page, size));
        return new LedgerPage(
                result.getContent().stream().map(this::ledgerView).toList(),
                new PageView(
                        result.getNumber(),
                        result.getSize(),
                        result.getTotalElements(),
                        result.getTotalPages()));
    }

    @Override
    @Transactional
    public LedgerEntryView grant(
            UUID userId, BigDecimal amount, UUID referenceId, String idempotencyKey) {
        requirePositiveCredit(amount);
        CreditWalletEntity wallet = lockWallet(userId);
        CreditLedgerEntity existing =
                findIdempotent(
                        wallet,
                        CreditLedgerEntryType.GRANT,
                        amount,
                        "PAYMENT",
                        referenceId,
                        idempotencyKey);
        if (existing != null) return ledgerView(existing);
        Instant now = clock.instant();
        wallet.grant(amount, now);
        return ledgerView(
                append(
                        wallet,
                        CreditLedgerEntryType.GRANT,
                        amount,
                        "PAYMENT",
                        referenceId,
                        idempotencyKey,
                        now));
    }

    @Override
    @Transactional
    public LedgerEntryView correct(
            UUID actorUserId,
            UUID userId,
            BigDecimal amount,
            UUID referenceId,
            String idempotencyKey,
            String reason) {
        requireNonZeroCredit(amount);
        CreditWalletEntity wallet = lockWallet(userId);
        CreditLedgerEntity existing =
                findIdempotent(
                        wallet,
                        CreditLedgerEntryType.CORRECTION,
                        amount,
                        "ADMIN_ADJUSTMENT",
                        referenceId,
                        idempotencyKey);
        if (existing != null) return ledgerView(existing);
        Instant now = clock.instant();
        wallet.correct(amount, now);
        CreditLedgerEntity entry =
                append(
                        wallet,
                        CreditLedgerEntryType.CORRECTION,
                        amount,
                        "ADMIN_ADJUSTMENT",
                        referenceId,
                        idempotencyKey,
                        now);
        audit.record(
                actorUserId,
                null,
                null,
                "CREDIT_CORRECTION_APPLIED",
                "CREDIT_LEDGER",
                entry.getId(),
                reason);
        return ledgerView(entry);
    }

    @Override
    @Transactional
    public UsageView reserveUsage(UsageReservation request) {
        requireNonNegativeCredit(request.estimatedAmount());
        UsageEventEntity existing = usageEvents.findByAiJobId(request.aiJobId()).orElse(null);
        if (existing != null) return requireSameReservation(existing, request);

        CreditWalletEntity wallet = lockWallet(request.fundingOwnerUserId());
        existing = usageEvents.findByAiJobId(request.aiJobId()).orElse(null);
        if (existing != null) return requireSameReservation(existing, request);
        Instant now = clock.instant();
        UUID usageId = UUID.randomUUID();
        UUID reservationLedgerId = null;
        if (request.estimatedAmount().signum() > 0) {
            wallet.reserve(request.estimatedAmount(), now);
            reservationLedgerId =
                    append(
                                    wallet,
                                    CreditLedgerEntryType.RESERVE,
                                    request.estimatedAmount(),
                                    "USAGE_EVENT",
                                    usageId,
                                    request.idempotencyKey(),
                                    now)
                            .getId();
        }
        UsageEventEntity usage =
                UsageEventEntity.create(
                        usageId,
                        request.aiJobId(),
                        request.projectId(),
                        request.fundingOwnerUserId(),
                        request.initiatedByMemberId(),
                        wallet.getId(),
                        request.entitlementFeatureId(),
                        request.estimatedAmount(),
                        reservationLedgerId,
                        now);
        usageEvents.save(usage);
        return usageView(usage);
    }

    @Override
    @Transactional
    public UsageView settleUsage(UUID aiJobId, BigDecimal actualAmount, String idempotencyKey) {
        requireNonNegativeCredit(actualAmount);
        UsageEventEntity usage = lockedUsage(aiJobId);
        if (usage.getStatus() == UsageStatus.CONSUMED) {
            if (usage.getActualAmount().compareTo(actualAmount) != 0) throw idempotencyConflict();
            return usageView(usage);
        }
        requireReserved(usage);
        CreditWalletEntity wallet = lockedWallet(usage.getWalletId());
        Instant now = clock.instant();
        wallet.settle(usage.getEstimatedAmount(), actualAmount, now);
        UUID settlementLedgerId = null;
        if (actualAmount.signum() > 0) {
            settlementLedgerId =
                    append(
                                    wallet,
                                    CreditLedgerEntryType.SETTLE,
                                    actualAmount,
                                    "USAGE_EVENT",
                                    usage.getId(),
                                    idempotencyKey,
                                    now)
                            .getId();
        } else if (usage.getEstimatedAmount().signum() > 0) {
            settlementLedgerId =
                    append(
                                    wallet,
                                    CreditLedgerEntryType.RELEASE,
                                    usage.getEstimatedAmount(),
                                    "USAGE_EVENT",
                                    usage.getId(),
                                    idempotencyKey,
                                    now)
                            .getId();
        }
        usage.consume(actualAmount, settlementLedgerId, now);
        return usageView(usage);
    }

    @Override
    @Transactional
    public UsageView releaseUsage(UUID aiJobId, String idempotencyKey) {
        UsageEventEntity usage = lockedUsage(aiJobId);
        if (usage.getStatus() == UsageStatus.RELEASED) return usageView(usage);
        requireReserved(usage);
        CreditWalletEntity wallet = lockedWallet(usage.getWalletId());
        Instant now = clock.instant();
        wallet.release(usage.getEstimatedAmount(), now);
        UUID ledgerId = null;
        if (usage.getEstimatedAmount().signum() > 0) {
            ledgerId =
                    append(
                                    wallet,
                                    CreditLedgerEntryType.RELEASE,
                                    usage.getEstimatedAmount(),
                                    "USAGE_EVENT",
                                    usage.getId(),
                                    idempotencyKey,
                                    now)
                            .getId();
        }
        usage.release(ledgerId, now);
        return usageView(usage);
    }

    private CreditWalletEntity lockWallet(UUID userId) {
        wallets.insertEmpty(UUID.randomUUID(), userId, clock.instant());
        return wallets.findByUserIdForUpdate(userId)
                .orElseThrow(() -> new IllegalStateException("Credit wallet was not stored"));
    }

    private CreditWalletEntity lockedWallet(UUID walletId) {
        return wallets.findByIdForUpdate(walletId)
                .orElseThrow(
                        () ->
                                new ApiException(
                                        HttpStatus.NOT_FOUND,
                                        ErrorCode.RESOURCE_NOT_FOUND,
                                        "Credit wallet was not found"));
    }

    private UsageEventEntity lockedUsage(UUID aiJobId) {
        return usageEvents
                .findByAiJobIdForUpdate(aiJobId)
                .orElseThrow(
                        () ->
                                new ApiException(
                                        HttpStatus.NOT_FOUND,
                                        ErrorCode.RESOURCE_NOT_FOUND,
                                        "Usage event was not found"));
    }

    private void requireReserved(UsageEventEntity usage) {
        if (usage.getStatus() != UsageStatus.RESERVED) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.INVALID_STATE_TRANSITION,
                    "Usage event is not reserved");
        }
    }

    private UsageView requireSameReservation(UsageEventEntity existing, UsageReservation request) {
        if (!existing.getProjectId().equals(request.projectId())
                || !existing.getFundingOwnerUserId().equals(request.fundingOwnerUserId())
                || !existing.getInitiatedByMemberId().equals(request.initiatedByMemberId())
                || !existing.getEntitlementFeatureId().equals(request.entitlementFeatureId())
                || existing.getEstimatedAmount().compareTo(request.estimatedAmount()) != 0) {
            throw idempotencyConflict();
        }
        return usageView(existing);
    }

    private CreditLedgerEntity findIdempotent(
            CreditWalletEntity wallet,
            CreditLedgerEntryType type,
            BigDecimal amount,
            String referenceType,
            UUID referenceId,
            String key) {
        CreditLedgerEntity existing = ledger.findByIdempotencyKey(key).orElse(null);
        if (existing == null) return null;
        if (!existing.getWalletId().equals(wallet.getId())
                || existing.getEntryType() != type
                || existing.getAmount().compareTo(amount) != 0
                || !Objects.equals(existing.getReferenceType(), referenceType)
                || !Objects.equals(existing.getReferenceId(), referenceId)) {
            throw idempotencyConflict();
        }
        return existing;
    }

    private CreditLedgerEntity append(
            CreditWalletEntity wallet,
            CreditLedgerEntryType type,
            BigDecimal amount,
            String referenceType,
            UUID referenceId,
            String key,
            Instant now) {
        return ledger.saveAndFlush(
                new CreditLedgerEntity(
                        UUID.randomUUID(),
                        wallet.getId(),
                        type,
                        amount,
                        wallet.getAvailableBalance(),
                        wallet.getReservedBalance(),
                        referenceType,
                        referenceId,
                        key,
                        now));
    }

    private WalletView walletView(CreditWalletEntity wallet) {
        return new WalletView(
                wallet.getId(),
                wallet.getUserId(),
                exactLong(wallet.getAvailableBalance()),
                exactLong(wallet.getReservedBalance()),
                wallet.getUpdatedAt());
    }

    private LedgerEntryView ledgerView(CreditLedgerEntity entry) {
        return new LedgerEntryView(
                entry.getId(),
                apiType(entry.getEntryType()),
                exactLong(entry.getAmount()),
                exactLong(entry.getAvailableAfter()),
                exactLong(entry.getReservedAfter()),
                entry.getReferenceType(),
                entry.getReferenceId() == null ? null : entry.getReferenceId().toString(),
                entry.getCreatedAt());
    }

    private UsageView usageView(UsageEventEntity usage) {
        return new UsageView(
                usage.getId(),
                usage.getAiJobId(),
                usage.getWalletId(),
                usage.getEstimatedAmount(),
                usage.getActualAmount(),
                usage.getStatus());
    }

    private ApiCreditLedgerEntryType apiType(CreditLedgerEntryType type) {
        return switch (type) {
            case GRANT -> ApiCreditLedgerEntryType.GRANT;
            case RESERVE -> ApiCreditLedgerEntryType.RESERVE;
            case SETTLE -> ApiCreditLedgerEntryType.SETTLE;
            case RELEASE -> ApiCreditLedgerEntryType.RELEASE;
            case CORRECTION -> ApiCreditLedgerEntryType.ADJUSTMENT;
        };
    }

    private void requirePositiveCredit(BigDecimal amount) {
        requireExactCredit(amount);
        if (amount.signum() <= 0) throw new IllegalArgumentException("Amount must be positive");
    }

    private void requireNonZeroCredit(BigDecimal amount) {
        requireExactCredit(amount);
        if (amount.signum() == 0) throw new IllegalArgumentException("Amount must be non-zero");
    }

    private void requireNonNegativeCredit(BigDecimal amount) {
        requireExactCredit(amount);
        if (amount.signum() < 0) throw new IllegalArgumentException("Amount must be non-negative");
    }

    private void requireExactCredit(BigDecimal amount) {
        if (amount == null) throw new IllegalArgumentException("Amount is required");
        exactLong(amount);
    }

    private long exactLong(BigDecimal value) {
        try {
            return value.longValueExact();
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("Credit amount must be an exact integer", exception);
        }
    }

    private ApiException idempotencyConflict() {
        return new ApiException(
                HttpStatus.CONFLICT,
                ErrorCode.IDEMPOTENCY_CONFLICT,
                "Idempotency identity conflicts with an existing credit effect");
    }
}
