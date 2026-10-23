package com.scigraphrag.core.modules.billing.service;

import com.scigraphrag.core.modules.billing.enums.PlanChangeTiming;
import com.scigraphrag.core.modules.billing.enums.SubscriptionStatus;
import java.time.Instant;
import java.util.UUID;

public interface SubscriptionService {
    SubscriptionView getCurrent(UUID userId);

    SubscriptionView cancel(UUID userId, String idempotencyKey, boolean atPeriodEnd, String reason);

    SubscriptionView changePlan(
            UUID userId, String idempotencyKey, UUID targetPlanId, PlanChangeTiming effectiveWhen);

    UUID activateFromPayment(UUID userId, UUID planId, Instant confirmedAt);

    int expireDueSubscriptions();

    void suspendPastDue(UUID userId, String reason);

    record SubscriptionView(
            UUID id,
            UUID userId,
            PlanService.PlanView plan,
            SubscriptionStatus status,
            Instant periodStart,
            Instant periodEnd,
            boolean cancelAtPeriodEnd,
            UUID scheduledPlanId) {}
}
