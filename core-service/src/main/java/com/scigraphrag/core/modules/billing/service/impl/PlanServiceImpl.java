package com.scigraphrag.core.modules.billing.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.billing.entity.PlanEntity;
import com.scigraphrag.core.modules.billing.entity.PlanFeatureEntity;
import com.scigraphrag.core.modules.billing.enums.PlanStatus;
import com.scigraphrag.core.modules.billing.repository.PlanFeatureJpaRepository;
import com.scigraphrag.core.modules.billing.repository.PlanJpaRepository;
import com.scigraphrag.core.modules.billing.service.PlanService;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class PlanServiceImpl implements PlanService {
    private final PlanJpaRepository plans;
    private final PlanFeatureJpaRepository planFeatures;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public List<PlanView> listActivePlans() {
        List<PlanEntity> available = plans.findAllAvailable(PlanStatus.ACTIVE, clock.instant());
        if (available.isEmpty()) return List.of();

        Map<UUID, List<PlanFeatureEntity>> featuresByPlan =
                planFeatures
                        .findAllByIdPlanIdIn(available.stream().map(PlanEntity::getId).toList())
                        .stream()
                        .collect(Collectors.groupingBy(value -> value.getId().getPlanId()));
        return available.stream()
                .map(plan -> view(plan, featuresByPlan.getOrDefault(plan.getId(), List.of())))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public PlanSelection selectPurchasableVersion(UUID planId) {
        PlanEntity plan =
                plans.findAvailableById(planId, PlanStatus.ACTIVE, clock.instant())
                        .orElseThrow(
                                () ->
                                        new ApiException(
                                                HttpStatus.NOT_FOUND,
                                                ErrorCode.RESOURCE_NOT_FOUND,
                                                "Plan version is not available"));
        return new PlanSelection(
                plan.getId(),
                plan.getCode(),
                plan.getVersionNumber(),
                plan.getBillingPeriod(),
                plan.getPriceAmount(),
                plan.getCurrency(),
                exactNonNegativeLong(plan.getIncludedCredits(), "included credits"));
    }

    @Override
    @Transactional(readOnly = true)
    public PlanView getVersion(UUID planId) {
        PlanEntity plan =
                plans.findById(planId)
                        .orElseThrow(
                                () ->
                                        new ApiException(
                                                HttpStatus.NOT_FOUND,
                                                ErrorCode.RESOURCE_NOT_FOUND,
                                                "Plan version was not found"));
        return view(plan, planFeatures.findAllByIdPlanId(planId));
    }

    private PlanView view(PlanEntity plan, List<PlanFeatureEntity> features) {
        return new PlanView(
                plan.getId(),
                plan.getCode(),
                plan.getVersionNumber(),
                plan.getName(),
                plan.getBillingPeriod(),
                plan.getPriceAmount(),
                plan.getCurrency(),
                exactNonNegativeLong(plan.getIncludedCredits(), "included credits"),
                plan.getStatus(),
                features.stream()
                        .sorted(
                                java.util.Comparator.comparing(
                                        value -> value.getFeature().getCode()))
                        .map(this::featureView)
                        .toList());
    }

    private PlanFeatureView featureView(PlanFeatureEntity value) {
        JsonNode costRule = value.getCostRule();
        String quotaPeriod = costRule == null ? null : costRule.path("quotaPeriod").asText(null);
        return new PlanFeatureView(
                value.getFeature().getCode(),
                value.getFeature().getName(),
                value.isEnabled(),
                value.getQuota() == null
                        ? null
                        : exactNonNegativeLong(value.getQuota(), "feature quota"),
                quotaPeriod,
                value.getFeature().isMetered());
    }

    private long exactNonNegativeLong(BigDecimal value, String field) {
        try {
            long exact = value.longValueExact();
            if (exact < 0) throw new ArithmeticException("negative");
            return exact;
        } catch (ArithmeticException exception) {
            throw new IllegalStateException(
                    "Stored " + field + " is not an exact integer", exception);
        }
    }
}
