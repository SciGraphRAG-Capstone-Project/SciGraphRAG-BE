package com.scigraphrag.core.modules.graph.controller;

import com.scigraphrag.core.common.api.ApiResponse;
import com.scigraphrag.core.common.web.CorrelationIdFilter;
import com.scigraphrag.core.common.web.CurrentUserId;
import com.scigraphrag.core.modules.graph.dto.request.CurationActionRequest;
import com.scigraphrag.core.modules.graph.dto.request.CurationDecisionRequest;
import com.scigraphrag.core.modules.graph.service.CurationService;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Validated
@RequiredArgsConstructor
public class GraphCurationController {
    private final CurationService service;

    @PostMapping("/api/v1/projects/{projectId}/graph/curation-actions")
    public ApiResponse<CurationService.Result> apply(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @RequestAttribute(CorrelationIdFilter.CORRELATION_ID_ATTRIBUTE) UUID correlationId,
            @PathVariable UUID projectId,
            @RequestHeader("Idempotency-Key")
                    @Size(min = 8, max = 128) @Pattern(regexp = "^[A-Za-z0-9._:-]+$") String key,
            @Valid @RequestBody CurationActionRequest request) {
        return ApiResponse.of(
                200,
                "Curation action processed",
                service.apply(actorId, projectId, correlationId, key, request));
    }

    @GetMapping("/api/v1/projects/{projectId}/graph/curation-requests")
    public ApiResponse<CurationService.RequestPage> list(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @PathVariable UUID projectId,
            @RequestParam(defaultValue = "PENDING") String status,
            @RequestParam(defaultValue = "0") @jakarta.validation.constraints.Min(0) int page,
            @RequestParam(defaultValue = "20")
                    @jakarta.validation.constraints.Min(1) @jakarta.validation.constraints.Max(100) int size) {
        return ApiResponse.of(
                200,
                "Curation requests retrieved",
                service.list(actorId, projectId, status, page, size));
    }

    @GetMapping("/api/v1/projects/{projectId}/graph/curation-requests/{requestId}")
    public ApiResponse<CurationService.RequestView> get(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @PathVariable UUID projectId,
            @PathVariable UUID requestId) {
        return ApiResponse.of(
                200, "Curation request retrieved", service.get(actorId, projectId, requestId));
    }

    @GetMapping("/api/v1/projects/{projectId}/graph/my-curation-requests")
    public ApiResponse<CurationService.RequestPage> listMine(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @PathVariable UUID projectId,
            @RequestParam(defaultValue = "ALL") String status,
            @RequestParam(defaultValue = "0") @jakarta.validation.constraints.Min(0) int page,
            @RequestParam(defaultValue = "20")
                    @jakarta.validation.constraints.Min(1) @jakarta.validation.constraints.Max(100) int size) {
        return ApiResponse.of(
                200,
                "My curation requests retrieved",
                service.listMine(actorId, projectId, status, page, size));
    }

    @GetMapping("/api/v1/projects/{projectId}/graph/my-curation-requests/{requestId}")
    public ApiResponse<CurationService.RequestView> getMine(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @PathVariable UUID projectId,
            @PathVariable UUID requestId) {
        return ApiResponse.of(
                200,
                "My curation request retrieved",
                service.getMine(actorId, projectId, requestId));
    }

    @PostMapping("/api/v1/projects/{projectId}/graph/curation-requests/{requestId}/decision")
    public ApiResponse<CurationService.Result> decide(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @RequestAttribute(CorrelationIdFilter.CORRELATION_ID_ATTRIBUTE) UUID correlationId,
            @PathVariable UUID projectId,
            @PathVariable UUID requestId,
            @RequestHeader("Idempotency-Key")
                    @Size(min = 8, max = 128) @Pattern(regexp = "^[A-Za-z0-9._:-]+$") String key,
            @Valid @RequestBody CurationDecisionRequest request) {
        return ApiResponse.of(
                200,
                "Curation request reviewed",
                service.decide(actorId, projectId, requestId, correlationId, key, request));
    }
}
