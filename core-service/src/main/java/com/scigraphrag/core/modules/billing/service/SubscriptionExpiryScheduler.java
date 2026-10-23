package com.scigraphrag.core.modules.billing.service;

import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class SubscriptionExpiryScheduler {
    private final SubscriptionService subscriptions;

    @Scheduled(cron = "${core.billing.subscription-expiry-cron:0 */15 * * * *}", zone = "UTC")
    public void expireDueSubscriptions() {
        subscriptions.expireDueSubscriptions();
    }
}
