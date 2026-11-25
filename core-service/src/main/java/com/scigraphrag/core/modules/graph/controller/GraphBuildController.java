package com.scigraphrag.core.modules.graph.controller;

import com.scigraphrag.core.common.api.ApiResponse;
import com.scigraphrag.core.common.web.CurrentUserId;
import com.scigraphrag.core.modules.graph.service.GraphBuildQueryService;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Validated
@RequiredArgsConstructor
public class GraphBuildController {
    private final GraphBuildQueryService service;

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
}
