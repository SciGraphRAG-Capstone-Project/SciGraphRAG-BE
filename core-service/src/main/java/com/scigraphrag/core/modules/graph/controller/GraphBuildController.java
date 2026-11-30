package com.scigraphrag.core.modules.graph.controller;

import com.scigraphrag.core.common.api.ApiResponse;
import com.scigraphrag.core.common.web.CurrentUserId;
import com.scigraphrag.core.modules.graph.dto.request.CreateGraphBuildRequest;
import com.scigraphrag.core.modules.graph.service.CreateGraphBuildService;
import com.scigraphrag.core.modules.graph.service.GraphBuildActivationService;
import com.scigraphrag.core.modules.graph.service.GraphBuildQueryService;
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
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Validated
@RequiredArgsConstructor
public class GraphBuildController {
    private final GraphBuildQueryService service;
    private final CreateGraphBuildService createService;
    private final GraphBuildActivationService activationService;

    @PostMapping("/api/v1/projects/{projectId}/graph-builds")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ApiResponse<CreateGraphBuildService.Accepted> create(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @PathVariable UUID projectId,
            @RequestHeader("Idempotency-Key")
                    @Size(min = 8, max = 128) @Pattern(regexp = "^[A-Za-z0-9._:-]+$") String idempotencyKey,
            @Valid @RequestBody CreateGraphBuildRequest request) {
        return ApiResponse.of(
                202,
                "Graph build accepted",
                createService.create(actorId, projectId, idempotencyKey, request));
    }

    @GetMapping("/api/v1/projects/{projectId}/graph-builds")
    public ApiResponse<GraphBuildQueryService.Page> list(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @PathVariable UUID projectId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return ApiResponse.of(
                200, "Graph builds retrieved", service.list(actorId, projectId, page, size));
    }

    @GetMapping("/api/v1/projects/{projectId}/graph-builds/active")
    public ApiResponse<GraphBuildQueryService.Build> active(
            @Parameter(hidden = true) @CurrentUserId UUID actorId, @PathVariable UUID projectId) {
        return ApiResponse.of(
                200, "Active graph build retrieved", service.active(actorId, projectId));
    }

    @GetMapping("/api/v1/projects/{projectId}/graph-builds/{buildId}")
    public ApiResponse<GraphBuildQueryService.Build> get(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @PathVariable UUID projectId,
            @PathVariable UUID buildId) {
        return ApiResponse.of(
                200, "Graph build retrieved", service.get(actorId, projectId, buildId));
    }

    @PostMapping("/api/v1/projects/{projectId}/graph-builds/{buildId}/activate")
    public ApiResponse<GraphBuildQueryService.Build> activate(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @PathVariable UUID projectId,
            @PathVariable UUID buildId) {
        return ApiResponse.of(
                200,
                "Graph build activated",
                activationService.activate(actorId, projectId, buildId));
    }
}
