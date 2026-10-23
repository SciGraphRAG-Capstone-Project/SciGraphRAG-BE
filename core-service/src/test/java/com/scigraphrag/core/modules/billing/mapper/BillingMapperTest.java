package com.scigraphrag.core.modules.billing.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import com.scigraphrag.core.modules.billing.enums.ApiPaymentStatus;
import com.scigraphrag.core.modules.billing.enums.BillingPeriod;
import com.scigraphrag.core.modules.billing.enums.PaymentStatus;
import com.scigraphrag.core.modules.billing.enums.PlanStatus;
import com.scigraphrag.core.modules.billing.service.PlanService;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

class BillingMapperTest {
    private final BillingMapper mapper = Mappers.getMapper(BillingMapper.class);

    @Test
    void mapsCompleteVersionedPlanResponseAndNullInputs() {
        PlanService.PlanView source =
                new PlanService.PlanView(
                        UUID.randomUUID(),
                        "PRO",
                        3,
                        "Pro",
                        BillingPeriod.MONTHLY,
                        new BigDecimal("199000.0000"),
                        "VND",
                        500,
                        PlanStatus.ACTIVE,
                        List.of(
                                new PlanService.PlanFeatureView(
                                        "GRAPH_BUILD", "Graph build", true, 10L, "MONTH", true)));

        var response = mapper.toResponse(source);

        assertThat(response.versionNumber()).isEqualTo(3);
        assertThat(response.priceAmount()).isEqualByComparingTo("199000.0000");
        assertThat(response.features())
                .singleElement()
                .satisfies(
                        feature -> {
                            assertThat(feature.code()).isEqualTo("GRAPH_BUILD");
                            assertThat(feature.quotaValue()).isEqualTo(10);
                        });
        assertThat(mapper.toResponse((PlanService.PlanFeatureView) null)).isNull();
        assertThat(mapper.toResponse((PlanService.PlanView) null)).isNull();
        assertThat(mapper.toPlanResponses(null)).isNull();
    }

    @Test
    void mapsEveryInternalPaymentStatusToThePublicContract() {
        assertThat(mapper.toApiStatus(null)).isNull();
        assertThat(mapper.toApiStatus(PaymentStatus.PENDING)).isEqualTo(ApiPaymentStatus.PENDING);
        assertThat(mapper.toApiStatus(PaymentStatus.SUCCEEDED)).isEqualTo(ApiPaymentStatus.PAID);
        assertThat(mapper.toApiStatus(PaymentStatus.FAILED)).isEqualTo(ApiPaymentStatus.FAILED);
        assertThat(mapper.toApiStatus(PaymentStatus.RECONCILIATION_REQUIRED))
                .isEqualTo(ApiPaymentStatus.FAILED);
        assertThat(mapper.toApiStatus(PaymentStatus.CANCELLED))
                .isEqualTo(ApiPaymentStatus.CANCELLED);
        assertThat(mapper.toApiStatus(PaymentStatus.EXPIRED)).isEqualTo(ApiPaymentStatus.EXPIRED);
    }
}
