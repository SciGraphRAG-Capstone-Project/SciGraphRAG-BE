package com.scigraphrag.core.modules.billing.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
import com.scigraphrag.core.modules.billing.service.impl.SubscriptionServiceImpl;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class SubscriptionServiceTest {
    private static final Instant NOW = Instant.parse("2026-10-22T00:00:00Z");

    @Mock private SubscriptionJpaRepository subscriptions;
    @Mock private PlanJpaRepository plans;
    @Mock private PlanService planService;
    @Mock private AuditService audit;

    private SubscriptionServiceImpl service;

    @BeforeEach
    void setUp() {
        service =
                new SubscriptionServiceImpl(
                        subscriptions, plans, planService, audit, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void activatesNewSubscriptionFromVerifiedPayment() {
        UUID userId = UUID.randomUUID();
        PlanEntity plan = plan(UUID.randomUUID(), BillingPeriod.MONTHLY);
        when(plans.findById(plan.getId())).thenReturn(Optional.of(plan));
        when(subscriptions.findCurrentByUserIdForUpdate(any(), any())).thenReturn(Optional.empty());
        ArgumentCaptor<SubscriptionEntity> saved =
                ArgumentCaptor.forClass(SubscriptionEntity.class);

        UUID subscriptionId = service.activateFromPayment(userId, plan.getId(), NOW);

        verify(subscriptions).save(saved.capture());
        assertThat(subscriptionId).isEqualTo(saved.getValue().getId());
        assertThat(saved.getValue().getStatus()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(saved.getValue().getPeriodEnd())
                .isEqualTo(Instant.parse("2026-11-22T00:00:00Z"));
    }

    @Test
    void renewsSameImmutablePlanVersionFromExistingPeriodEnd() {
        UUID userId = UUID.randomUUID();
        PlanEntity plan = plan(UUID.randomUUID(), BillingPeriod.QUARTERLY);
        SubscriptionEntity existing =
                SubscriptionEntity.create(
                        UUID.randomUUID(),
                        userId,
                        plan.getId(),
                        NOW.minusSeconds(100),
                        NOW.plusSeconds(100),
                        NOW.minusSeconds(100));
        when(plans.findById(plan.getId())).thenReturn(Optional.of(plan));
        when(subscriptions.findCurrentByUserIdForUpdate(any(), any()))
                .thenReturn(Optional.of(existing));

        assertThat(service.activateFromPayment(userId, plan.getId(), NOW))
                .isEqualTo(existing.getId());
        assertThat(existing.getPeriodEnd())
                .isEqualTo(NOW.plusSeconds(100).atZone(ZoneOffset.UTC).plusMonths(3).toInstant());
    }

    @Test
    void schedulesNextPeriodPlanButRequiresPaymentForImmediateChange() {
        UUID userId = UUID.randomUUID();
        PlanEntity currentPlan = plan(UUID.randomUUID(), BillingPeriod.MONTHLY);
        PlanEntity targetPlan = plan(UUID.randomUUID(), BillingPeriod.YEARLY);
        SubscriptionEntity current = active(userId, currentPlan.getId());
        when(subscriptions.findCurrentByUserIdForUpdate(any(), any()))
                .thenReturn(Optional.of(current));
        when(plans.findAvailableById(targetPlan.getId(), PlanStatus.ACTIVE, NOW))
                .thenReturn(Optional.of(targetPlan));
        when(planService.getVersion(currentPlan.getId())).thenReturn(view(currentPlan));

        var scheduled =
                service.changePlan(
                        userId, "change-key-123", targetPlan.getId(), PlanChangeTiming.NEXT_PERIOD);
        assertThat(scheduled.scheduledPlanId()).isEqualTo(targetPlan.getId());

        assertThatThrownBy(
                        () ->
                                service.changePlan(
                                        userId,
                                        "change-key-456",
                                        targetPlan.getId(),
                                        PlanChangeTiming.IMMEDIATELY))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        failure ->
                                assertThat(failure.errorCode())
                                        .isEqualTo(ErrorCode.PAYMENT_STATE_CONFLICT));
    }

    @Test
    void suspendsPastDueAndExpiresDueSubscriptions() {
        UUID userId = UUID.randomUUID();
        SubscriptionEntity active = active(userId, UUID.randomUUID());
        when(subscriptions.findCurrentByUserIdForUpdate(any(), any()))
                .thenReturn(Optional.of(active));
        service.suspendPastDue(userId, "Renewal failed");
        assertThat(active.getStatus()).isEqualTo(SubscriptionStatus.PAST_DUE);

        when(subscriptions.findExpiredForUpdate(any(), any())).thenReturn(List.of(active));
        assertThat(service.expireDueSubscriptions()).isEqualTo(1);
        assertThat(active.getStatus()).isEqualTo(SubscriptionStatus.EXPIRED);
    }

    @Test
    void cancellationAtPeriodEndRetainsBenefitUntilExpiry() {
        UUID userId = UUID.randomUUID();
        SubscriptionEntity active = active(userId, UUID.randomUUID());
        when(subscriptions.findCurrentByUserIdForUpdate(any(), any()))
                .thenReturn(Optional.of(active));
        when(planService.getVersion(active.getPlanId()))
                .thenReturn(view(plan(active.getPlanId(), BillingPeriod.MONTHLY)));

        var result = service.cancel(userId, "cancel-key-123", true, "No longer needed");

        assertThat(result.status()).isEqualTo(SubscriptionStatus.CANCEL_AT_PERIOD_END);
        assertThat(result.cancelAtPeriodEnd()).isTrue();
        assertThat(result.periodEnd()).isAfter(NOW);
    }

    @Test
    void immediateCancellationTerminatesBenefitAndAcceptsBlankReason() {
        UUID userId = UUID.randomUUID();
        SubscriptionEntity active = active(userId, UUID.randomUUID());
        when(subscriptions.findCurrentByUserIdForUpdate(any(), any()))
                .thenReturn(Optional.of(active));
        when(planService.getVersion(active.getPlanId()))
                .thenReturn(view(plan(active.getPlanId(), BillingPeriod.MONTHLY)));

        var result = service.cancel(userId, "cancel-key-456", false, " ");

        assertThat(result.status()).isEqualTo(SubscriptionStatus.CANCELLED);
        assertThat(result.cancelAtPeriodEnd()).isFalse();
    }

    @Test
    void expiresSubscriptionWhenReadAfterEffectivePeriod() {
        UUID userId = UUID.randomUUID();
        SubscriptionEntity expired =
                SubscriptionEntity.create(
                        UUID.randomUUID(),
                        userId,
                        UUID.randomUUID(),
                        NOW.minusSeconds(3600),
                        NOW.minusSeconds(1),
                        NOW.minusSeconds(3600));
        when(subscriptions.findCurrentByUserId(any(), any())).thenReturn(Optional.of(expired));

        when(planService.getVersion(expired.getPlanId()))
                .thenReturn(view(plan(expired.getPlanId(), BillingPeriod.MONTHLY)));

        assertThat(service.getCurrent(userId).status()).isEqualTo(SubscriptionStatus.EXPIRED);
        assertThat(expired.getStatus()).isEqualTo(SubscriptionStatus.EXPIRED);
    }

    private SubscriptionEntity active(UUID userId, UUID planId) {
        return SubscriptionEntity.create(
                UUID.randomUUID(),
                userId,
                planId,
                NOW.minusSeconds(60),
                NOW.plusSeconds(3600),
                NOW);
    }

    private PlanEntity plan(UUID id, BillingPeriod period) {
        return new PlanEntity(
                id,
                "PRO",
                1,
                "Pro",
                period,
                BigDecimal.valueOf(99000),
                "VND",
                BigDecimal.valueOf(100),
                PlanStatus.ACTIVE,
                NOW.minusSeconds(60),
                null,
                NOW.minusSeconds(60));
    }

    private PlanService.PlanView view(PlanEntity plan) {
        return new PlanService.PlanView(
                plan.getId(),
                plan.getCode(),
                plan.getVersionNumber(),
                plan.getName(),
                plan.getBillingPeriod(),
                plan.getPriceAmount(),
                plan.getCurrency(),
                plan.getIncludedCredits().longValueExact(),
                plan.getStatus(),
                List.of());
    }
}
