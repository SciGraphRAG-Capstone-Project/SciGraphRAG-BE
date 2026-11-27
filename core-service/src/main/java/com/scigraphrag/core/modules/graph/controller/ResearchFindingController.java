package com.scigraphrag.core.modules.graph.controller;

import com.scigraphrag.core.common.api.ApiResponse;
import com.scigraphrag.core.common.web.CorrelationIdFilter;
import com.scigraphrag.core.common.web.CurrentUserId;
import com.scigraphrag.core.modules.graph.dto.request.SaveResearchFindingRequest;
import com.scigraphrag.core.modules.graph.service.ResearchFindingService;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Validated
@RequiredArgsConstructor
public class ResearchFindingController {
    private final ResearchFindingService service;

    @GetMapping("/api/v1/projects/{projectId}/findings")
    public ApiResponse<ResearchFindingService.Page> list(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @PathVariable UUID projectId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return ApiResponse.of(
                200, "Research Findings retrieved", service.list(actorId, projectId, page, size));
    }

    @PostMapping("/api/v1/projects/{projectId}/findings")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<ResearchFindingService.Finding> save(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @RequestAttribute(CorrelationIdFilter.CORRELATION_ID_ATTRIBUTE) UUID correlationId,
            @PathVariable UUID projectId,
            @RequestHeader("Idempotency-Key")
                    @Size(min = 8, max = 128) @Pattern(regexp = "^[A-Za-z0-9._:-]+$") String key,
            @Valid @RequestBody SaveResearchFindingRequest request) {
        return ApiResponse.of(
                201,
                "Research Finding saved",
                service.save(actorId, projectId, correlationId, key, request));
    }

    @GetMapping("/api/v1/projects/{projectId}/findings/{findingId}")
    public ApiResponse<ResearchFindingService.Finding> get(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @RequestAttribute(CorrelationIdFilter.CORRELATION_ID_ATTRIBUTE) UUID correlationId,
            @PathVariable UUID projectId,
            @PathVariable UUID findingId) {
        return ApiResponse.of(
                200,
                "Research Finding retrieved",
                service.get(actorId, projectId, correlationId, findingId));
    }
}
