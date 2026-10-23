package com.scigraphrag.core.modules.billing.controller;

import com.scigraphrag.core.common.api.ApiResponse;
import com.scigraphrag.core.common.web.CurrentUserId;
import com.scigraphrag.core.modules.billing.dto.response.CreditLedgerPageResponse;
import com.scigraphrag.core.modules.billing.dto.response.CreditWalletResponse;
import com.scigraphrag.core.modules.billing.mapper.BillingMapper;
import com.scigraphrag.core.modules.billing.service.CreditService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/credits/me")
@Validated
@RequiredArgsConstructor
public class CreditController {
    private final CreditService service;
    private final BillingMapper mapper;

    @GetMapping
    public ApiResponse<CreditWalletResponse> getWallet(@CurrentUserId UUID userId) {
        return ApiResponse.of(
                200, "Credit wallet retrieved", mapper.toResponse(service.getWallet(userId)));
    }

    @GetMapping("/ledger")
    public ApiResponse<CreditLedgerPageResponse> listLedger(
            @CurrentUserId UUID userId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return ApiResponse.of(
                200,
                "Credit ledger retrieved",
                mapper.toResponse(service.listLedger(userId, page, size)));
    }
}
