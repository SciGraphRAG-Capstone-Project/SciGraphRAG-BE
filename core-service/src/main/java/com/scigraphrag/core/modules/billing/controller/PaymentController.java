package com.scigraphrag.core.modules.billing.controller;

import com.scigraphrag.core.common.api.ApiResponse;
import com.scigraphrag.core.common.web.CurrentUserId;
import com.scigraphrag.core.modules.billing.dto.request.CreateCheckoutRequest;
import com.scigraphrag.core.modules.billing.dto.response.PaymentResponse;
import com.scigraphrag.core.modules.billing.mapper.BillingMapper;
import com.scigraphrag.core.modules.billing.service.PaymentService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Validated
@RequiredArgsConstructor
public class PaymentController {
    private final PaymentService service;
    private final BillingMapper mapper;

    @PostMapping("/api/v1/payments/checkout")
    public ResponseEntity<ApiResponse<PaymentResponse>> createCheckout(
            @CurrentUserId UUID userId,
            @RequestHeader("Idempotency-Key") @Pattern(regexp = "^[A-Za-z0-9._:-]{8,128}$") String idempotencyKey,
            @Valid @RequestBody CreateCheckoutRequest request) {
        PaymentResponse response =
                mapper.toResponse(
                        service.createCheckout(userId, idempotencyKey, mapper.toDraft(request)));
        return ResponseEntity.status(201)
                .body(ApiResponse.of(201, "Payment checkout created", response));
    }
}
