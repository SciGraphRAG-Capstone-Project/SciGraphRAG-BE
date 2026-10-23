package com.scigraphrag.core.modules.billing.dto.request;

import com.scigraphrag.core.modules.billing.enums.PlanChangeTiming;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

public record ChangePlanRequest(
        @NotNull UUID targetPlanId, @NotNull PlanChangeTiming effectiveWhen) {}
