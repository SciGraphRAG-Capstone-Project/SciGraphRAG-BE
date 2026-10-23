package com.scigraphrag.core.modules.billing.controller;

import com.scigraphrag.core.common.api.ApiResponse;
import com.scigraphrag.core.common.web.CurrentUserId;
import com.scigraphrag.core.modules.billing.dto.request.CancelSubscriptionRequest;
import com.scigraphrag.core.modules.billing.dto.request.ChangePlanRequest;
import com.scigraphrag.core.modules.billing.dto.response.SubscriptionResponse;
import com.scigraphrag.core.modules.billing.mapper.BillingMapper;
import com.scigraphrag.core.modules.billing.service.SubscriptionService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/subscriptions/me")
@RequiredArgsConstructor
public class SubscriptionController {
    private final SubscriptionService service;
    private final BillingMapper mapper;

    @GetMapping
    public ApiResponse<SubscriptionResponse> getCurrent(@CurrentUserId UUID userId) {
        return ApiResponse.of(
                200,
                "Current subscription retrieved",
                mapper.toResponse(service.getCurrent(userId)));
    }

    @PostMapping("/cancel")
    public ApiResponse<SubscriptionResponse> cancel(
            @CurrentUserId UUID userId,
            @RequestHeader("Idempotency-Key") @Pattern(regexp = "^[A-Za-z0-9._:-]{8,128}$") String idempotencyKey,
            @Valid @RequestBody CancelSubscriptionRequest request) {
        return ApiResponse.of(
                200,
                "Subscription cancellation applied",
                mapper.toResponse(
                        service.cancel(
                                userId, idempotencyKey, request.atPeriodEnd(), request.reason())));
    }

    @PostMapping("/change-plan")
    public ApiResponse<SubscriptionResponse> changePlan(
            @CurrentUserId UUID userId,
            @RequestHeader("Idempotency-Key") @Pattern(regexp = "^[A-Za-z0-9._:-]{8,128}$") String idempotencyKey,
            @Valid @RequestBody ChangePlanRequest request) {
        return ApiResponse.of(
                200,
                "Subscription plan change applied",
                mapper.toResponse(
                        service.changePlan(
                                userId,
                                idempotencyKey,
                                request.targetPlanId(),
                                request.effectiveWhen())));
    }
}
