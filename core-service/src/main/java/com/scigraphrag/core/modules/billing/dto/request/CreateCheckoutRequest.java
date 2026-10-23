package com.scigraphrag.core.modules.billing.dto.request;

import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.util.UUID;

public record CreateCheckoutRequest(
        @NotNull UUID planId, @NotNull URI returnUrl, @NotNull URI cancelUrl) {}
