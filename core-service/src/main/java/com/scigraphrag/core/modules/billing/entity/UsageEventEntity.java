package com.scigraphrag.core.modules.billing.entity;

import com.scigraphrag.core.modules.billing.enums.UsageStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "usage_events")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class UsageEventEntity {
    @Id private UUID id;

    @Column(name = "ai_job_id", nullable = false, unique = true)
    private UUID aiJobId;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(name = "funding_owner_user_id", nullable = false)
    private UUID fundingOwnerUserId;

    @Column(name = "initiated_by_member_id", nullable = false)
    private UUID initiatedByMemberId;

    @Column(name = "wallet_id", nullable = false)
    private UUID walletId;

    @Column(name = "entitlement_feature_id", nullable = false)
    private UUID entitlementFeatureId;

    @Column(name = "estimated_amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal estimatedAmount;

    @Column(name = "actual_amount", precision = 19, scale = 4)
    private BigDecimal actualAmount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private UsageStatus status;

    @Column(name = "reservation_ledger_id")
    private UUID reservationLedgerId;

    @Column(name = "settlement_ledger_id")
    private UUID settlementLedgerId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    public static UsageEventEntity create(
            UUID id,
            UUID aiJobId,
            UUID projectId,
            UUID fundingOwnerUserId,
            UUID initiatedByMemberId,
            UUID walletId,
            UUID entitlementFeatureId,
            BigDecimal estimatedAmount,
            UUID reservationLedgerId,
            Instant now) {
        return new UsageEventEntity(
                id,
                aiJobId,
                projectId,
                fundingOwnerUserId,
                initiatedByMemberId,
                walletId,
                entitlementFeatureId,
                estimatedAmount,
                null,
                UsageStatus.RESERVED,
                reservationLedgerId,
                null,
                now,
                null);
    }

    public void consume(BigDecimal actualAmount, UUID ledgerId, Instant now) {
        this.actualAmount = actualAmount;
        this.status = UsageStatus.CONSUMED;
        this.settlementLedgerId = ledgerId;
        this.completedAt = now;
    }

    public void release(UUID ledgerId, Instant now) {
        this.actualAmount = BigDecimal.ZERO;
        this.status = UsageStatus.RELEASED;
        this.settlementLedgerId = ledgerId;
        this.completedAt = now;
    }
}
