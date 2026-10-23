package com.scigraphrag.core.modules.billing.dto.request;

import jakarta.validation.constraints.Size;

public record CancelSubscriptionRequest(boolean atPeriodEnd, @Size(max = 500) String reason) {}
