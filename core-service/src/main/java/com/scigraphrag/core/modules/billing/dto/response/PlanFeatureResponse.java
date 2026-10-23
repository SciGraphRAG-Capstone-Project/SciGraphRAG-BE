package com.scigraphrag.core.modules.billing.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record PlanFeatureResponse(
        String code,
        String name,
        boolean enabled,
        Long quotaValue,
        String quotaPeriod,
        boolean metered) {}
