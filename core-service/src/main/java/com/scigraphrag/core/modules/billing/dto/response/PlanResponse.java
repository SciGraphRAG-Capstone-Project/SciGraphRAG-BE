package com.scigraphrag.core.modules.billing.dto.response;

import com.scigraphrag.core.modules.billing.enums.BillingPeriod;
import com.scigraphrag.core.modules.billing.enums.PlanStatus;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public record PlanResponse(
        UUID id,
        String code,
        int versionNumber,
        String name,
        BillingPeriod billingPeriod,
        BigDecimal priceAmount,
        String currency,
        long includedCredits,
        PlanStatus status,
        List<PlanFeatureResponse> features) {}
