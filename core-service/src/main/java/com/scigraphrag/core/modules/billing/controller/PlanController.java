package com.scigraphrag.core.modules.billing.controller;

import com.scigraphrag.core.common.api.ApiResponse;
import com.scigraphrag.core.modules.billing.dto.response.PlanResponse;
import com.scigraphrag.core.modules.billing.mapper.BillingMapper;
import com.scigraphrag.core.modules.billing.service.PlanService;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class PlanController {
    private final PlanService service;
    private final BillingMapper mapper;

    @GetMapping("/api/v1/plans")
    public ApiResponse<List<PlanResponse>> listActivePlans() {
        return ApiResponse.of(
                200, "Plans retrieved", mapper.toPlanResponses(service.listActivePlans()));
    }
}
