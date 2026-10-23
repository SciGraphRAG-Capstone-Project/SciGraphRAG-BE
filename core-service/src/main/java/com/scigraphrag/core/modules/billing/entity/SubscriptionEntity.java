package com.scigraphrag.core.modules.billing.entity;

import com.scigraphrag.core.modules.billing.enums.SubscriptionStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "subscriptions")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class SubscriptionEntity {
    @Id private UUID id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "plan_id", nullable = false)
    private UUID planId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private SubscriptionStatus status;

    @Column(name = "period_start", nullable = false)
    private Instant periodStart;

    @Column(name = "period_end", nullable = false)
    private Instant periodEnd;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    @Column(name = "scheduled_plan_id")
    private UUID scheduledPlanId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public static SubscriptionEntity create(
            UUID id,
            UUID userId,
            UUID planId,
            Instant periodStart,
            Instant periodEnd,
            Instant now) {
        return new SubscriptionEntity(
                id,
                userId,
                planId,
                SubscriptionStatus.ACTIVE,
                periodStart,
                periodEnd,
                null,
                null,
                now,
                now);
    }

    public void renew(Instant newPeriodEnd, Instant now) {
        status = SubscriptionStatus.ACTIVE;
        periodEnd = newPeriodEnd;
        cancelledAt = null;
        scheduledPlanId = null;
        updatedAt = now;
    }

    public void schedulePlan(UUID targetPlanId, Instant now) {
        scheduledPlanId = targetPlanId;
        updatedAt = now;
    }

    public void cancel(boolean atPeriodEnd, Instant now) {
        status =
                atPeriodEnd
                        ? SubscriptionStatus.CANCEL_AT_PERIOD_END
                        : SubscriptionStatus.CANCELLED;
        cancelledAt = now;
        scheduledPlanId = null;
        updatedAt = now;
    }

    public void markPastDue(Instant now) {
        status = SubscriptionStatus.PAST_DUE;
        updatedAt = now;
    }

    public void expire(Instant now) {
        status = SubscriptionStatus.EXPIRED;
        scheduledPlanId = null;
        updatedAt = now;
    }
}
