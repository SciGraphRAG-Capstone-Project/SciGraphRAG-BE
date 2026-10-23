package com.scigraphrag.core.modules.billing.service.impl;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.billing.entity.PlanFeatureEntity;
import com.scigraphrag.core.modules.billing.entity.SubscriptionEntity;
import com.scigraphrag.core.modules.billing.enums.SubscriptionStatus;
import com.scigraphrag.core.modules.billing.repository.PlanFeatureJpaRepository;
import com.scigraphrag.core.modules.billing.repository.SubscriptionJpaRepository;
import com.scigraphrag.core.modules.billing.service.OwnerEntitlementService;
import com.scigraphrag.core.modules.project.enums.MemberStatus;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import com.scigraphrag.core.modules.project.enums.ProjectStatus;
import com.scigraphrag.core.modules.project.repository.ProjectJpaRepository;
import com.scigraphrag.core.modules.project.repository.ProjectMemberJpaRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class OwnerEntitlementServiceImpl implements OwnerEntitlementService {
    private static final Set<SubscriptionStatus> CURRENT =
            EnumSet.of(
                    SubscriptionStatus.TRIAL,
                    SubscriptionStatus.ACTIVE,
                    SubscriptionStatus.PAST_DUE,
                    SubscriptionStatus.CANCEL_AT_PERIOD_END);
    private static final Set<SubscriptionStatus> ELIGIBLE =
            EnumSet.of(
                    SubscriptionStatus.TRIAL,
                    SubscriptionStatus.ACTIVE,
                    SubscriptionStatus.CANCEL_AT_PERIOD_END);

    private final ProjectJpaRepository projects;
    private final ProjectMemberJpaRepository members;
    private final SubscriptionJpaRepository subscriptions;
    private final PlanFeatureJpaRepository planFeatures;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public OwnerEntitlement requireEntitlement(
            UUID projectId, String featureCode, BigDecimal projectedUsage) {
        if (featureCode == null || featureCode.isBlank()) {
            throw new IllegalArgumentException("featureCode is required");
        }
        if (projectedUsage == null || projectedUsage.signum() < 0) {
            throw new IllegalArgumentException("projectedUsage must be non-negative");
        }
        projects.findByIdAndStatus(projectId, ProjectStatus.ACTIVE)
                .orElseThrow(
                        () ->
                                new ApiException(
                                        HttpStatus.NOT_FOUND,
                                        ErrorCode.RESOURCE_NOT_FOUND,
                                        "Active Project was not found"));
        var owner =
                members.findByProjectIdAndRoleAndStatus(
                                projectId, ProjectRole.OWNER, MemberStatus.ACTIVE)
                        .orElseThrow(() -> denied("Project does not have an active funding Owner"));
        SubscriptionEntity subscription =
                subscriptions
                        .findCurrentByUserId(owner.getUserId(), CURRENT)
                        .filter(value -> ELIGIBLE.contains(value.getStatus()))
                        .filter(value -> value.getPeriodEnd().isAfter(clock.instant()))
                        .orElseThrow(
                                () -> denied("Project Owner does not have an active entitlement"));
        PlanFeatureEntity planFeature =
                planFeatures
                        .findByPlanIdAndFeatureCode(subscription.getPlanId(), featureCode)
                        .filter(PlanFeatureEntity::isEnabled)
                        .filter(value -> value.getFeature().isActive())
                        .orElseThrow(
                                () -> denied("Owner plan does not include the requested feature"));
        if (planFeature.getQuota() != null
                && projectedUsage.compareTo(planFeature.getQuota()) > 0) {
            throw new ApiException(
                    HttpStatus.PAYMENT_REQUIRED,
                    ErrorCode.QUOTA_EXCEEDED,
                    "Requested usage exceeds the Owner plan quota");
        }
        return new OwnerEntitlement(
                owner.getUserId(),
                subscription.getId(),
                subscription.getPlanId(),
                planFeature.getFeature().getId(),
                planFeature.getFeature().getCode(),
                planFeature.getQuota(),
                planFeature.getUnitCost());
    }

    private ApiException denied(String message) {
        return new ApiException(
                HttpStatus.PAYMENT_REQUIRED, ErrorCode.ENTITLEMENT_REQUIRED, message);
    }
}
