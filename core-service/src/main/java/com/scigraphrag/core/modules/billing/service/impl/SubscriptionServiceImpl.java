package com.scigraphrag.core.modules.billing.service.impl;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.billing.entity.PlanEntity;
import com.scigraphrag.core.modules.billing.entity.SubscriptionEntity;
import com.scigraphrag.core.modules.billing.enums.BillingPeriod;
import com.scigraphrag.core.modules.billing.enums.PlanChangeTiming;
import com.scigraphrag.core.modules.billing.enums.PlanStatus;
import com.scigraphrag.core.modules.billing.enums.SubscriptionStatus;
import com.scigraphrag.core.modules.billing.repository.PlanJpaRepository;
import com.scigraphrag.core.modules.billing.repository.SubscriptionJpaRepository;
import com.scigraphrag.core.modules.billing.service.PlanService;
import com.scigraphrag.core.modules.billing.service.SubscriptionService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class SubscriptionServiceImpl implements SubscriptionService {
    private static final Set<SubscriptionStatus> CURRENT =
            EnumSet.of(
                    SubscriptionStatus.TRIAL,
                    SubscriptionStatus.ACTIVE,
                    SubscriptionStatus.PAST_DUE,
                    SubscriptionStatus.CANCEL_AT_PERIOD_END);
    private static final Set<SubscriptionStatus> BENEFIT_ELIGIBLE =
            EnumSet.of(
                    SubscriptionStatus.TRIAL,
                    SubscriptionStatus.ACTIVE,
                    SubscriptionStatus.CANCEL_AT_PERIOD_END);

    private final SubscriptionJpaRepository subscriptions;
    private final PlanJpaRepository plans;
    private final PlanService planService;
    private final AuditService audit;
    private final Clock clock;

    @Override
    @Transactional
    public SubscriptionView getCurrent(UUID userId) {
        Instant now = clock.instant();
        SubscriptionEntity subscription = current(userId, false);
        if (!subscription.getPeriodEnd().isAfter(now)) {
            subscription.expire(now);
        }
        return view(subscription);
    }

    @Override
    @Transactional
    public SubscriptionView cancel(
            UUID userId, String idempotencyKey, boolean atPeriodEnd, String reason) {
        SubscriptionEntity subscription = current(userId, true);
        Instant now = clock.instant();
        if (!subscription.getPeriodEnd().isAfter(now)) {
            subscription.expire(now);
            throw invalidTransition("Expired subscription cannot be cancelled");
        }
        if (subscription.getStatus() == SubscriptionStatus.CANCELLED
                || subscription.getStatus() == SubscriptionStatus.EXPIRED) {
            throw invalidTransition("Subscription is already terminal");
        }
        subscription.cancel(atPeriodEnd, now);
        audit.record(
                userId,
                null,
                null,
                atPeriodEnd ? "SUBSCRIPTION_CANCELLATION_SCHEDULED" : "SUBSCRIPTION_CANCELLED",
                "SUBSCRIPTION",
                subscription.getId(),
                auditReason(reason, idempotencyKey));
        return view(subscription);
    }

    @Override
    @Transactional
    public SubscriptionView changePlan(
            UUID userId, String idempotencyKey, UUID targetPlanId, PlanChangeTiming effectiveWhen) {
        SubscriptionEntity subscription = current(userId, true);
        Instant now = clock.instant();
        PlanEntity target = availablePlan(targetPlanId, now);
        if (subscription.getPlanId().equals(targetPlanId)) return view(subscription);
        if (effectiveWhen == PlanChangeTiming.IMMEDIATELY) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.PAYMENT_STATE_CONFLICT,
                    "Immediate paid plan changes require a confirmed checkout");
        }
        subscription.schedulePlan(target.getId(), now);
        audit.record(
                userId,
                null,
                null,
                "SUBSCRIPTION_PLAN_CHANGE_SCHEDULED",
                "SUBSCRIPTION",
                subscription.getId(),
                "Target plan " + target.getId() + "; idempotency=" + idempotencyKey);
        return view(subscription);
    }

    @Override
    @Transactional
    public UUID activateFromPayment(UUID userId, UUID planId, Instant confirmedAt) {
        PlanEntity plan = plans.findById(planId).orElseThrow(this::paymentPlanMissing);
        SubscriptionEntity current =
                subscriptions.findCurrentByUserIdForUpdate(userId, CURRENT).orElse(null);
        if (current != null && current.getPlanId().equals(planId)) {
            Instant start =
                    current.getPeriodEnd().isAfter(confirmedAt)
                            ? current.getPeriodEnd()
                            : confirmedAt;
            current.renew(periodEnd(start, plan.getBillingPeriod()), confirmedAt);
            audit.record(
                    null,
                    null,
                    null,
                    "SUBSCRIPTION_RENEWED",
                    "SUBSCRIPTION",
                    current.getId(),
                    "Verified payment renewed selected plan version");
            return current.getId();
        }
        if (current != null) {
            current.cancel(false, confirmedAt);
            subscriptions.saveAndFlush(current);
        }
        SubscriptionEntity activated =
                SubscriptionEntity.create(
                        UUID.randomUUID(),
                        userId,
                        planId,
                        confirmedAt,
                        periodEnd(confirmedAt, plan.getBillingPeriod()),
                        confirmedAt);
        subscriptions.save(activated);
        audit.record(
                null,
                null,
                null,
                "SUBSCRIPTION_ACTIVATED",
                "SUBSCRIPTION",
                activated.getId(),
                "Verified payment activated selected plan version");
        return activated.getId();
    }

    @Override
    @Transactional
    public int expireDueSubscriptions() {
        Instant now = clock.instant();
        var due = subscriptions.findExpiredForUpdate(CURRENT, now);
        due.forEach(
                subscription -> {
                    subscription.expire(now);
                    audit.record(
                            null,
                            null,
                            null,
                            "SUBSCRIPTION_EXPIRED",
                            "SUBSCRIPTION",
                            subscription.getId(),
                            "Effective period ended");
                });
        return due.size();
    }

    @Override
    @Transactional
    public void suspendPastDue(UUID userId, String reason) {
        SubscriptionEntity subscription = current(userId, true);
        if (!BENEFIT_ELIGIBLE.contains(subscription.getStatus())) {
            throw invalidTransition("Subscription cannot enter past-due state");
        }
        subscription.markPastDue(clock.instant());
        audit.record(
                null,
                null,
                null,
                "SUBSCRIPTION_PAST_DUE",
                "SUBSCRIPTION",
                subscription.getId(),
                reason);
    }

    private SubscriptionEntity current(UUID userId, boolean lock) {
        return (lock
                        ? subscriptions.findCurrentByUserIdForUpdate(userId, CURRENT)
                        : subscriptions.findCurrentByUserId(userId, CURRENT))
                .orElseThrow(this::notFound);
    }

    private PlanEntity availablePlan(UUID planId, Instant now) {
        return plans.findAvailableById(planId, PlanStatus.ACTIVE, now)
                .orElseThrow(
                        () ->
                                new ApiException(
                                        HttpStatus.NOT_FOUND,
                                        ErrorCode.RESOURCE_NOT_FOUND,
                                        "Target plan version is not available"));
    }

    private SubscriptionView view(SubscriptionEntity subscription) {
        return new SubscriptionView(
                subscription.getId(),
                subscription.getUserId(),
                planService.getVersion(subscription.getPlanId()),
                subscription.getStatus(),
                subscription.getPeriodStart(),
                subscription.getPeriodEnd(),
                subscription.getStatus() == SubscriptionStatus.CANCEL_AT_PERIOD_END,
                subscription.getScheduledPlanId());
    }

    private Instant periodEnd(Instant start, BillingPeriod period) {
        var dateTime = start.atZone(ZoneOffset.UTC);
        return switch (period) {
            case MONTHLY -> dateTime.plusMonths(1).toInstant();
            case QUARTERLY -> dateTime.plusMonths(3).toInstant();
            case YEARLY -> dateTime.plusYears(1).toInstant();
        };
    }

    private String auditReason(String reason, String idempotencyKey) {
        String safeReason = reason == null || reason.isBlank() ? "No reason supplied" : reason;
        return safeReason + "; idempotency=" + idempotencyKey;
    }

    private ApiException notFound() {
        return new ApiException(
                HttpStatus.NOT_FOUND,
                ErrorCode.RESOURCE_NOT_FOUND,
                "Current subscription was not found");
    }

    private ApiException invalidTransition(String message) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.INVALID_STATE_TRANSITION, message);
    }

    private ApiException paymentPlanMissing() {
        return new ApiException(
                HttpStatus.CONFLICT,
                ErrorCode.PAYMENT_STATE_CONFLICT,
                "Payment references an unknown plan version");
    }
}
