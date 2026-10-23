package com.scigraphrag.core.modules.billing.service;

import com.scigraphrag.core.modules.billing.enums.BillingPeriod;
import com.scigraphrag.core.modules.billing.enums.PlanStatus;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public interface PlanService {
    List<PlanView> listActivePlans();

    PlanSelection selectPurchasableVersion(UUID planId);

    PlanView getVersion(UUID planId);

    record PlanFeatureView(
            String code,
            String name,
            boolean enabled,
            Long quotaValue,
            String quotaPeriod,
            boolean metered) {}

    record PlanView(
            UUID id,
            String code,
            int versionNumber,
            String name,
            BillingPeriod billingPeriod,
            BigDecimal priceAmount,
            String currency,
            long includedCredits,
            PlanStatus status,
            List<PlanFeatureView> features) {}

    record PlanSelection(
            UUID planId,
            String code,
            int versionNumber,
            BillingPeriod billingPeriod,
            BigDecimal priceAmount,
            String currency,
            long includedCredits) {}
}
