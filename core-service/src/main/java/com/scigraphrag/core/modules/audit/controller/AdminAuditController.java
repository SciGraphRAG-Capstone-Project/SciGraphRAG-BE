package com.scigraphrag.core.modules.audit.controller;

import com.scigraphrag.core.common.api.ApiResponse;
import com.scigraphrag.core.common.web.CurrentUserId;
import com.scigraphrag.core.modules.audit.dto.response.AuditEventPageResponse;
import com.scigraphrag.core.modules.audit.service.AdminAuditService;
import io.swagger.v3.oas.annotations.Parameter;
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
@RequestMapping("/api/v1/admin/audit-events")
@RequiredArgsConstructor
@Validated
public class AdminAuditController {
    private final AdminAuditService service;

    @GetMapping
    public ApiResponse<AuditEventPageResponse> list(
            @Parameter(hidden = true) @CurrentUserId UUID actorUserId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            @RequestParam(required = false) String action,
            @RequestParam(required = false) String targetType,
            @RequestParam(required = false) UUID targetId) {
        return ApiResponse.of(
                200,
                "Audit events retrieved",
                service.list(actorUserId, page, size, action, targetType, targetId));
    }
}
