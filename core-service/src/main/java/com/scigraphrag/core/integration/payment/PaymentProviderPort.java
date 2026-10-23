package com.scigraphrag.core.integration.payment;

import java.net.URI;
import java.time.Instant;

public interface PaymentProviderPort {
    CheckoutResult createCheckout(CheckoutCommand command);

    record CheckoutCommand(
            long orderCode,
            long amount,
            String description,
            URI returnUrl,
            URI cancelUrl,
            Instant expiresAt) {}

    record CheckoutResult(
            long orderCode,
            long amount,
            String status,
            String providerReference,
            URI checkoutUrl) {}
}
