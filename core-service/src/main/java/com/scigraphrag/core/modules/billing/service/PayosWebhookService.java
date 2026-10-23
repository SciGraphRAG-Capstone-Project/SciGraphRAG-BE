package com.scigraphrag.core.modules.billing.service;

public interface PayosWebhookService {
    void receive(byte[] rawBody);
}
