package com.scigraphrag.core.modules.billing.controller;

import com.scigraphrag.core.common.api.ApiResponse;
import com.scigraphrag.core.modules.billing.service.PayosWebhookService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class PayosWebhookController {
    private final PayosWebhookService service;

    @PostMapping(path = "/api/v1/webhooks/payos", consumes = "application/json")
    public ResponseEntity<ApiResponse<Void>> receive(@RequestBody byte[] rawBody) {
        service.receive(rawBody);
        return ResponseEntity.ok(ApiResponse.of(200, "PayOS webhook accepted", null));
    }
}
