package com.scigraphrag.core.modules.billing.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.scigraphrag.core.modules.billing.enums.ApiPaymentStatus;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.util.UUID;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record PaymentResponse(
        UUID id,
        String orderCode,
        UUID planId,
        UUID subscriptionId,
        BigDecimal amount,
        String currency,
        ApiPaymentStatus status,
        URI checkoutUrl,
        Instant expiresAt,
        Instant createdAt,
        Instant completedAt) {}
