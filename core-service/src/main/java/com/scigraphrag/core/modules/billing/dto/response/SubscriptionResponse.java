package com.scigraphrag.core.modules.billing.dto.response;

import com.scigraphrag.core.modules.billing.enums.SubscriptionStatus;
import java.time.Instant;
import java.util.UUID;

public record SubscriptionResponse(
        UUID id,
        UUID userId,
        PlanResponse plan,
        SubscriptionStatus status,
        Instant periodStart,
        Instant periodEnd,
        boolean cancelAtPeriodEnd,
        UUID scheduledPlanId) {}
