package com.scigraphrag.core.modules.billing.dto.request;

import com.fasterxml.jackson.databind.JsonNode;

public record PayosWebhookRequest(
        String code, String desc, Boolean success, JsonNode data, String signature) {}
