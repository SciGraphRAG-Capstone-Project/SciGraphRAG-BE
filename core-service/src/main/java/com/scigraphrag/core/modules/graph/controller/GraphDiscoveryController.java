package com.scigraphrag.core.modules.graph.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.common.api.ApiResponse;
import com.scigraphrag.core.common.web.CorrelationIdFilter;
import com.scigraphrag.core.common.web.CurrentUserId;
import com.scigraphrag.core.modules.graph.dto.request.GraphQaRequest;
import com.scigraphrag.core.modules.graph.dto.request.GraphQueryRequest;
import com.scigraphrag.core.modules.graph.dto.request.HiddenPathOverviewRequest;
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
    private final ObjectMapper objectMapper;

    @PostMapping("/api/v1/projects/{projectId}/graph/query")
    public ApiResponse<Object> query(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @RequestAttribute(CorrelationIdFilter.CORRELATION_ID_ATTRIBUTE) UUID correlationId,
            @PathVariable UUID projectId,
            @RequestParam(required = false) UUID buildId,
            @Valid @RequestBody GraphQueryRequest request) {
        return ApiResponse.of(
                200,
                "Project graph queried",
                publicData(discovery.query(actorId, projectId, correlationId, buildId, request)));
    }

    @GetMapping("/api/v1/projects/{projectId}/graph/entities/{entityId}/evidence")
    public ApiResponse<Object> entityEvidence(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @RequestAttribute(CorrelationIdFilter.CORRELATION_ID_ATTRIBUTE) UUID correlationId,
            @PathVariable UUID projectId,
            @RequestParam(required = false) UUID buildId,
            @PathVariable UUID entityId) {
        return ApiResponse.of(
                200,
                "Entity evidence retrieved",
                publicData(
                        discovery.evidence(
                                actorId, projectId, correlationId, buildId, "ENTITY", entityId)));
    }

    @GetMapping("/api/v1/projects/{projectId}/graph/relations/{relationId}/evidence")
    public ApiResponse<Object> relationEvidence(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @RequestAttribute(CorrelationIdFilter.CORRELATION_ID_ATTRIBUTE) UUID correlationId,
            @PathVariable UUID projectId,
            @RequestParam(required = false) UUID buildId,
            @PathVariable UUID relationId) {
        return ApiResponse.of(
                200,
                "Relation evidence retrieved",
                publicData(
                        discovery.evidence(
                                actorId,
                                projectId,
                                correlationId,
                                buildId,
                                "RELATION",
                                relationId)));
    }

    @PostMapping("/api/v1/projects/{projectId}/graph/qa")
    public ApiResponse<Object> ask(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @RequestAttribute(CorrelationIdFilter.CORRELATION_ID_ATTRIBUTE) UUID correlationId,
            @PathVariable UUID projectId,
            @RequestHeader("Idempotency-Key")
                    @Size(min = 8, max = 128) @Pattern(regexp = "^[A-Za-z0-9._:-]+$") String key,
            @Valid @RequestBody GraphQaRequest request) {
        return ApiResponse.of(
                200,
                "Graph question completed",
                publicData(research.ask(actorId, projectId, correlationId, key, request)));
    }

    @PostMapping("/api/v1/projects/{projectId}/graph/hidden-paths")
    public ApiResponse<Object> hiddenPaths(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @RequestAttribute(CorrelationIdFilter.CORRELATION_ID_ATTRIBUTE) UUID correlationId,
            @PathVariable UUID projectId,
            @RequestHeader("Idempotency-Key")
                    @Size(min = 8, max = 128) @Pattern(regexp = "^[A-Za-z0-9._:-]+$") String key,
            @Valid @RequestBody HiddenPathRequest request) {
        return ApiResponse.of(
                200,
                "Hidden paths discovered",
                publicData(research.hiddenPaths(actorId, projectId, correlationId, key, request)));
    }

    @PostMapping("/api/v1/projects/{projectId}/graph/hidden-paths/overview")
    public ApiResponse<Object> hiddenPathOverview(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @RequestAttribute(CorrelationIdFilter.CORRELATION_ID_ATTRIBUTE) UUID correlationId,
            @PathVariable UUID projectId,
            @RequestHeader("Idempotency-Key")
                    @Size(min = 8, max = 128) @Pattern(regexp = "^[A-Za-z0-9._:-]+$") String key,
            @Valid @RequestBody HiddenPathOverviewRequest request) {
        return ApiResponse.of(
                200,
                "Hidden path overview retrieved",
                publicData(
                        research.hiddenPathOverview(
                                actorId, projectId, correlationId, key, request)));
    }

    @GetMapping("/api/v1/projects/{projectId}/graph/assertions")
    public ApiResponse<Object> assertions(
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
                publicData(
                        discovery.assertions(
                                actorId, projectId, correlationId, status, query, page, size)));
    }

    private Object publicData(JsonNode data) {
        return objectMapper.convertValue(data, Object.class);
    }
}
