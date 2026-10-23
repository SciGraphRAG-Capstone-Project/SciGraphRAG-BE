package com.scigraphrag.core.modules.billing.service;

import com.scigraphrag.core.modules.billing.enums.PaymentStatus;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.util.UUID;

public interface PaymentService {
    PaymentView createCheckout(UUID userId, String idempotencyKey, CheckoutDraft draft);

    record CheckoutDraft(UUID planId, URI returnUrl, URI cancelUrl) {}

    record PaymentView(
            UUID id,
            String orderCode,
            UUID planId,
            UUID subscriptionId,
            BigDecimal amount,
            String currency,
            PaymentStatus status,
            URI checkoutUrl,
            Instant expiresAt,
            Instant createdAt,
            Instant completedAt) {}
}
