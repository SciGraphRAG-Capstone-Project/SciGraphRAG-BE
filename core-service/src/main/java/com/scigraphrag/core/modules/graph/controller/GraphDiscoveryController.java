package com.scigraphrag.core.modules.graph.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.scigraphrag.core.common.api.ApiResponse;
import com.scigraphrag.core.common.web.CorrelationIdFilter;
import com.scigraphrag.core.common.web.CurrentUserId;
import com.scigraphrag.core.modules.graph.dto.request.GraphQaRequest;
import com.scigraphrag.core.modules.graph.dto.request.GraphQueryRequest;
import com.scigraphrag.core.modules.graph.dto.request.HiddenPathRequest;
import com.scigraphrag.core.modules.graph.service.GraphDiscoveryService;
import com.scigraphrag.core.modules.graph.service.ResearchResultService;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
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
public class GraphDiscoveryController {
    private final GraphDiscoveryService discovery;
    private final ResearchResultService research;

    @PostMapping("/api/v1/projects/{projectId}/graph/query")
    public ApiResponse<JsonNode> query(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @RequestAttribute(CorrelationIdFilter.CORRELATION_ID_ATTRIBUTE) UUID correlationId,
            @PathVariable UUID projectId,
            @Valid @RequestBody GraphQueryRequest request) {
        return ApiResponse.of(
                200,
                "Project graph queried",
                discovery.query(actorId, projectId, correlationId, request));
    }

    @GetMapping("/api/v1/projects/{projectId}/graph/entities/{entityId}/evidence")
    public ApiResponse<JsonNode> entityEvidence(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @RequestAttribute(CorrelationIdFilter.CORRELATION_ID_ATTRIBUTE) UUID correlationId,
            @PathVariable UUID projectId,
            @PathVariable UUID entityId) {
        return ApiResponse.of(
                200,
                "Entity evidence retrieved",
                discovery.evidence(actorId, projectId, correlationId, "ENTITY", entityId));
    }

    @GetMapping("/api/v1/projects/{projectId}/graph/relations/{relationId}/evidence")
    public ApiResponse<JsonNode> relationEvidence(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @RequestAttribute(CorrelationIdFilter.CORRELATION_ID_ATTRIBUTE) UUID correlationId,
            @PathVariable UUID projectId,
            @PathVariable UUID relationId) {
        return ApiResponse.of(
                200,
                "Relation evidence retrieved",
                discovery.evidence(actorId, projectId, correlationId, "RELATION", relationId));
    }

    @PostMapping("/api/v1/projects/{projectId}/graph/qa")
    public ApiResponse<JsonNode> ask(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @RequestAttribute(CorrelationIdFilter.CORRELATION_ID_ATTRIBUTE) UUID correlationId,
            @PathVariable UUID projectId,
            @RequestHeader("Idempotency-Key")
                    @Size(min = 8, max = 128) @Pattern(regexp = "^[A-Za-z0-9._:-]+$") String key,
            @Valid @RequestBody GraphQaRequest request) {
        return ApiResponse.of(
                200,
                "Graph question completed",
                research.ask(actorId, projectId, correlationId, key, request));
    }

    @PostMapping("/api/v1/projects/{projectId}/graph/hidden-paths")
    public ApiResponse<JsonNode> hiddenPaths(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @RequestAttribute(CorrelationIdFilter.CORRELATION_ID_ATTRIBUTE) UUID correlationId,
            @PathVariable UUID projectId,
            @RequestHeader("Idempotency-Key")
                    @Size(min = 8, max = 128) @Pattern(regexp = "^[A-Za-z0-9._:-]+$") String key,
            @Valid @RequestBody HiddenPathRequest request) {
        return ApiResponse.of(
                200,
                "Hidden paths discovered",
                research.hiddenPaths(actorId, projectId, correlationId, key, request));
    }

    @GetMapping("/api/v1/projects/{projectId}/graph/assertions")
    public ApiResponse<JsonNode> assertions(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @RequestAttribute(CorrelationIdFilter.CORRELATION_ID_ATTRIBUTE) UUID correlationId,
            @PathVariable UUID projectId,
            @RequestParam(required = false) @Pattern(regexp = "ACCEPTED|NEEDS_REVIEW") String status,
            @RequestParam(required = false) @Size(max = 500) String query,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return ApiResponse.of(
                200,
                "Graph assertions retrieved",
                discovery.assertions(actorId, projectId, correlationId, status, query, page, size));
    }
}
