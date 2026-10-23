package com.scigraphrag.core.modules.billing.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.billing.entity.EntitlementFeatureEntity;
import com.scigraphrag.core.modules.billing.entity.PlanEntity;
import com.scigraphrag.core.modules.billing.entity.PlanFeatureEntity;
import com.scigraphrag.core.modules.billing.entity.PlanFeatureId;
import com.scigraphrag.core.modules.billing.enums.BillingPeriod;
import com.scigraphrag.core.modules.billing.enums.PlanStatus;
import com.scigraphrag.core.modules.billing.repository.PlanFeatureJpaRepository;
import com.scigraphrag.core.modules.billing.repository.PlanJpaRepository;
import com.scigraphrag.core.modules.billing.service.impl.PlanServiceImpl;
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
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class PlanServiceTest {
    private static final Instant NOW = Instant.parse("2026-10-22T00:00:00Z");

    @Mock private PlanJpaRepository plans;
    @Mock private PlanFeatureJpaRepository planFeatures;
    private PlanService service;

    @BeforeEach
    void setUp() {
        service = new PlanServiceImpl(plans, planFeatures, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void listsOnlyRepositoryApprovedVersionsWithServerAuthoritativeBenefits() {
        UUID planId = UUID.randomUUID();
        UUID featureId = UUID.randomUUID();
        PlanEntity plan = plan(planId, 2, new BigDecimal("199000.0000"), new BigDecimal("500"));
        EntitlementFeatureEntity feature =
                new EntitlementFeatureEntity(
                        featureId, "GRAPH_BUILD", "Graph build", null, true, true, NOW);
        PlanFeatureEntity planFeature =
                new PlanFeatureEntity(
                        new PlanFeatureId(planId, featureId),
                        feature,
                        true,
                        new BigDecimal("10"),
                        new BigDecimal("5"),
                        new ObjectMapper().valueToTree(java.util.Map.of("quotaPeriod", "MONTH")));
        when(plans.findAllAvailable(PlanStatus.ACTIVE, NOW)).thenReturn(List.of(plan));
        when(planFeatures.findAllByIdPlanIdIn(List.of(planId))).thenReturn(List.of(planFeature));

        List<PlanService.PlanView> result = service.listActivePlans();

        assertThat(result)
                .singleElement()
                .satisfies(
                        view -> {
                            assertThat(view.id()).isEqualTo(planId);
                            assertThat(view.versionNumber()).isEqualTo(2);
                            assertThat(view.priceAmount()).isEqualByComparingTo("199000.0000");
                            assertThat(view.includedCredits()).isEqualTo(500);
                            assertThat(view.features())
                                    .singleElement()
                                    .satisfies(
                                            value -> {
                                                assertThat(value.code()).isEqualTo("GRAPH_BUILD");
                                                assertThat(value.quotaValue()).isEqualTo(10);
                                                assertThat(value.quotaPeriod()).isEqualTo("MONTH");
                                                assertThat(value.metered()).isTrue();
                                            });
                        });
    }

    @Test
    void returnsAnExactImmutableSelectionForTheRequestedVersion() {
        UUID planId = UUID.randomUUID();
        PlanEntity selected = plan(planId, 1, new BigDecimal("99000.0000"), new BigDecimal("100"));
        when(plans.findAvailableById(planId, PlanStatus.ACTIVE, NOW))
                .thenReturn(Optional.of(selected));

        PlanService.PlanSelection result = service.selectPurchasableVersion(planId);

        assertThat(result.planId()).isEqualTo(planId);
        assertThat(result.versionNumber()).isEqualTo(1);
        assertThat(result.priceAmount()).isEqualByComparingTo("99000.0000");
        assertThat(result.includedCredits()).isEqualTo(100);
        verify(plans).findAvailableById(planId, PlanStatus.ACTIVE, NOW);
    }

    @Test
    void rejectsUnavailableOrNonIntegralCommercialValues() {
        UUID missingId = UUID.randomUUID();
        when(plans.findAvailableById(missingId, PlanStatus.ACTIVE, NOW))
                .thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.selectPurchasableVersion(missingId))
                .isInstanceOf(ApiException.class)
                .hasMessage("Plan version is not available");

        PlanEntity invalid = plan(UUID.randomUUID(), 1, BigDecimal.ONE, new BigDecimal("1.5000"));
        when(plans.findAllAvailable(PlanStatus.ACTIVE, NOW)).thenReturn(List.of(invalid));
        when(planFeatures.findAllByIdPlanIdIn(List.of(invalid.getId()))).thenReturn(List.of());
        assertThatThrownBy(service::listActivePlans)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Stored included credits is not an exact integer");
    }

    private PlanEntity plan(UUID id, int version, BigDecimal price, BigDecimal credits) {
        return new PlanEntity(
                id,
                "PRO",
                version,
                "Pro",
                BillingPeriod.MONTHLY,
                price,
                "VND",
                credits,
                PlanStatus.ACTIVE,
                NOW.minusSeconds(60),
                NOW.plusSeconds(3600),
                NOW.minusSeconds(120));
    }
}
