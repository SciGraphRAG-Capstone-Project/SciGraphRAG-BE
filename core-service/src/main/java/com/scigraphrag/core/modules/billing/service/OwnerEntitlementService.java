package com.scigraphrag.core.modules.billing.service;

import java.math.BigDecimal;
import java.util.UUID;

public interface OwnerEntitlementService {
    OwnerEntitlement requireEntitlement(
            UUID projectId, String featureCode, BigDecimal projectedUsage);

    record OwnerEntitlement(
            UUID ownerUserId,
            UUID subscriptionId,
            UUID planId,
            UUID entitlementFeatureId,
            String featureCode,
            BigDecimal quota,
            BigDecimal unitCost) {}
}
