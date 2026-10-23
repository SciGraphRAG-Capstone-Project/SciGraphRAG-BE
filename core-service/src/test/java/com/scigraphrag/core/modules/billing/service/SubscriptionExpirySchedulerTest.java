package com.scigraphrag.core.modules.billing.service;

import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class SubscriptionExpirySchedulerTest {
    @Mock private SubscriptionService subscriptions;

    @Test
    void delegatesPeriodicExpiryToTransactionalLifecycleService() {
        new SubscriptionExpiryScheduler(subscriptions).expireDueSubscriptions();

        verify(subscriptions).expireDueSubscriptions();
    }
}
