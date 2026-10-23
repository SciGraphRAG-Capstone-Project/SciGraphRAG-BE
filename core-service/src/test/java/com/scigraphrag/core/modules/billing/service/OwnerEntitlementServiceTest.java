package com.scigraphrag.core.modules.billing.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.billing.entity.EntitlementFeatureEntity;
import com.scigraphrag.core.modules.billing.entity.PlanFeatureEntity;
import com.scigraphrag.core.modules.billing.entity.PlanFeatureId;
import com.scigraphrag.core.modules.billing.entity.SubscriptionEntity;
import com.scigraphrag.core.modules.billing.repository.PlanFeatureJpaRepository;
import com.scigraphrag.core.modules.billing.repository.SubscriptionJpaRepository;
import com.scigraphrag.core.modules.billing.service.impl.OwnerEntitlementServiceImpl;
import com.scigraphrag.core.modules.project.entity.ProjectEntity;
import com.scigraphrag.core.modules.project.entity.ProjectMemberEntity;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import com.scigraphrag.core.modules.project.repository.ProjectJpaRepository;
import com.scigraphrag.core.modules.project.repository.ProjectMemberJpaRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class OwnerEntitlementServiceTest {
    private static final Instant NOW = Instant.parse("2026-10-22T00:00:00Z");

    @Mock private ProjectJpaRepository projects;
    @Mock private ProjectMemberJpaRepository members;
    @Mock private SubscriptionJpaRepository subscriptions;
    @Mock private PlanFeatureJpaRepository planFeatures;

    private OwnerEntitlementServiceImpl service;
    private UUID projectId;
    private UUID ownerId;
    private UUID planId;
    private SubscriptionEntity subscription;

    @BeforeEach
    void setUp() {
        service =
                new OwnerEntitlementServiceImpl(
                        projects,
                        members,
                        subscriptions,
                        planFeatures,
                        Clock.fixed(NOW, ZoneOffset.UTC));
        projectId = UUID.randomUUID();
        ownerId = UUID.randomUUID();
        planId = UUID.randomUUID();
        subscription =
                SubscriptionEntity.create(
                        UUID.randomUUID(),
                        ownerId,
                        planId,
                        NOW.minusSeconds(60),
                        NOW.plusSeconds(3600),
                        NOW);
        when(projects.findByIdAndStatus(any(), any()))
                .thenReturn(
                        Optional.of(
                                ProjectEntity.create(projectId, "Project", null, ownerId, NOW)));
        when(members.findByProjectIdAndRoleAndStatus(any(), any(), any()))
                .thenReturn(
                        Optional.of(
                                ProjectMemberEntity.create(
                                        UUID.randomUUID(),
                                        projectId,
                                        ownerId,
                                        ProjectRole.OWNER,
                                        NOW)));
        when(subscriptions.findCurrentByUserId(any(), any())).thenReturn(Optional.of(subscription));
    }

    @Test
    void resolvesEntitlementFromProjectOwnerPlan() {
        when(planFeatures.findByPlanIdAndFeatureCode(planId, "GRAPH_BUILD"))
                .thenReturn(Optional.of(feature(BigDecimal.TEN)));

        var result = service.requireEntitlement(projectId, "GRAPH_BUILD", BigDecimal.valueOf(3));

        assertThat(result.ownerUserId()).isEqualTo(ownerId);
        assertThat(result.subscriptionId()).isEqualTo(subscription.getId());
        assertThat(result.planId()).isEqualTo(planId);
    }

    @Test
    void rejectsQuotaExceededIndependentlyFromProjectPermission() {
        when(planFeatures.findByPlanIdAndFeatureCode(planId, "GRAPH_BUILD"))
                .thenReturn(Optional.of(feature(BigDecimal.ONE)));

        assertThatThrownBy(
                        () ->
                                service.requireEntitlement(
                                        projectId, "GRAPH_BUILD", BigDecimal.valueOf(2)))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        failure ->
                                assertThat(failure.errorCode())
                                        .isEqualTo(ErrorCode.QUOTA_EXCEEDED));
    }

    @Test
    void rejectsMissingPlanEntitlement() {
        when(planFeatures.findByPlanIdAndFeatureCode(planId, "GRAPH_BUILD"))
                .thenReturn(Optional.empty());

        assertThatThrownBy(
                        () -> service.requireEntitlement(projectId, "GRAPH_BUILD", BigDecimal.ZERO))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        failure ->
                                assertThat(failure.errorCode())
                                        .isEqualTo(ErrorCode.ENTITLEMENT_REQUIRED));
    }

    @Test
    void pastDueSubscriptionSuspendsPaidEntitlement() {
        subscription.markPastDue(NOW);

        assertThatThrownBy(
                        () -> service.requireEntitlement(projectId, "GRAPH_BUILD", BigDecimal.ZERO))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        failure ->
                                assertThat(failure.errorCode())
                                        .isEqualTo(ErrorCode.ENTITLEMENT_REQUIRED));
    }

    private PlanFeatureEntity feature(BigDecimal quota) {
        EntitlementFeatureEntity feature =
                new EntitlementFeatureEntity(
                        UUID.randomUUID(), "GRAPH_BUILD", "Graph build", null, true, true, NOW);
        return new PlanFeatureEntity(
                new PlanFeatureId(planId, feature.getId()),
                feature,
                true,
                quota,
                BigDecimal.ONE,
                null);
    }
}
