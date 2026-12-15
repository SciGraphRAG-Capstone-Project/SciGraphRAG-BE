package com.scigraphrag.core.modules.graph.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.integration.ai.client.AiGraphClient;
import com.scigraphrag.core.integration.ai.dto.AiGraphDtos.*;
import com.scigraphrag.core.modules.authorization.enums.ProjectPermissionCode;
import com.scigraphrag.core.modules.graph.dto.request.GraphQueryRequest;
import com.scigraphrag.core.modules.paper.service.PaperLibraryService;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class GraphDiscoveryService {
    private final GraphAccessService access;
    private final AiGraphClient client;
    private final PaperLibraryService papers;

    public JsonNode query(
            UUID actorId, UUID projectId, UUID correlationId, GraphQueryRequest request) {
        return query(actorId, projectId, correlationId, null, request);
    }

    public JsonNode query(
            UUID actorId,
            UUID projectId,
            UUID correlationId,
            UUID requestedBuildId,
            GraphQueryRequest request) {
        var readAccess =
                access.requireReadBuild(
                        actorId, projectId, ProjectPermissionCode.GRAPH_VIEW, requestedBuildId);
        var scope = readAccess.access();
        if (!readAccess.active() && !isHistoricalOverview(request)) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.BUILD_VERSION_CONFLICT,
                    "Historical graph builds are read-only and do not support search or traversal");
        }
        if (hasDuplicates(request.entityIds())
                || hasDuplicates(request.entityTypes())
                || hasDuplicates(request.relationTypes())) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    ErrorCode.VALIDATION_ERROR,
                    "Graph query filters must contain unique values");
        }
        if (request.offset() != null
                && (!isHistoricalOverview(request)
                        || !Integer.valueOf(1).equals(request.maxDepth()))) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    ErrorCode.VALIDATION_ERROR,
                    "Graph pagination is only available for the full overview");
        }
        try {
            Envelope response =
                    client.query(
                            new com.scigraphrag.core.integration.ai.dto.AiGraphDtos
                                    .GraphQueryRequest(
                                    correlationId,
                                    projectId,
                                    actorId,
                                    scope.memberId(),
                                    scope.buildId(),
                                    request.queryType().name(),
                                    request.text(),
                                    nullToEmpty(request.entityIds()),
                                    nullToEmpty(request.entityTypes()),
                                    nullToEmpty(request.relationTypes()),
                                    request.maxDepth() == null ? 2 : request.maxDepth(),
                                    request.maxNodes() == null ? 100 : request.maxNodes(),
                                    request.offset() == null ? 0 : request.offset()));
            JsonNode validated =
                    validate(response, scope.buildId(), null, "nodes", "edges", "truncated");
            if (validated instanceof ObjectNode object) {
                object.put("readOnly", !readAccess.active());
                object.put("buildNumber", readAccess.buildNumber());
            }
            return validated;
        } catch (RuntimeException failure) {
            throw AiGraphCallSupport.map(failure);
        }
    }

    public JsonNode evidence(
            UUID actorId, UUID projectId, UUID correlationId, String targetType, UUID targetId) {
        return evidence(actorId, projectId, correlationId, null, targetType, targetId);
    }

    public JsonNode evidence(
            UUID actorId,
            UUID projectId,
            UUID correlationId,
            UUID requestedBuildId,
            String targetType,
            UUID targetId) {
        var scope =
                access.requireReadBuild(
                                actorId,
                                projectId,
                                ProjectPermissionCode.GRAPH_EVIDENCE_VIEW,
                                requestedBuildId)
                        .access();
        try {
            Envelope response =
                    client.evidence(
                            new EvidenceRequest(
                                    correlationId,
                                    projectId,
                                    actorId,
                                    scope.memberId(),
                                    scope.buildId(),
                                    targetType,
                                    targetId));
            JsonNode data =
                    validate(
                            response,
                            scope.buildId(),
                            targetId,
                            "targetType",
                            "evidence",
                            "assertions");
            if (!targetType.equals(data.path("targetType").asText())) throw invalid();
            enrichPaperTitles(scope.userId(), scope.projectId(), data, new HashMap<>());
            return data;
        } catch (RuntimeException failure) {
            throw AiGraphCallSupport.map(failure);
        }
    }

    public JsonNode assertions(
            UUID actorId,
            UUID projectId,
            UUID correlationId,
            String status,
            String query,
            int page,
            int size) {
        var scope = access.require(actorId, projectId, ProjectPermissionCode.GRAPH_REVIEW, false);
        try {
            Envelope response =
                    client.assertions(
                            new AssertionSearchRequest(
                                    correlationId,
                                    projectId,
                                    actorId,
                                    scope.memberId(),
                                    scope.buildId(),
                                    status,
                                    query,
                                    page,
                                    size));
            JsonNode data = requireData(response);
            if (!data.path("items").isArray() || !data.path("page").isObject()) throw invalid();
            return data;
        } catch (RuntimeException failure) {
            if (failure instanceof ApiException api) throw api;
            throw AiGraphCallSupport.map(failure);
        }
    }

    private static JsonNode validate(
            Envelope response,
            UUID buildId,
            UUID targetId,
            String requiredOne,
            String requiredTwo,
            String requiredThree) {
        JsonNode data = requireData(response);
        if (!buildId.toString().equals(data.path("buildId").asText())
                || !data.has(requiredOne)
                || !data.has(requiredTwo)
                || !data.has(requiredThree)
                || (targetId != null
                        && !targetId.toString().equals(data.path("targetId").asText()))) {
            throw invalid();
        }
        return data;
    }

    static JsonNode requireData(Envelope response) {
        if (response == null
                || response.code() != 200
                || response.data() == null
                || !response.data().isObject()) {
            throw invalid();
        }
        return response.data();
    }

    private static ApiException invalid() {
        return new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE,
                ErrorCode.AI_SERVICE_UNAVAILABLE,
                "AI graph response is incompatible with the active build");
    }

    private static <T> List<T> nullToEmpty(List<T> value) {
        return value == null ? List.of() : List.copyOf(value);
    }

    private static <T> boolean hasDuplicates(List<T> values) {
        return values != null && new HashSet<>(values).size() != values.size();
    }

    private static boolean isHistoricalOverview(GraphQueryRequest request) {
        return request.queryType() == GraphQueryRequest.QueryType.SEARCH
                && (request.text() == null || request.text().isBlank())
                && nullToEmpty(request.entityIds()).isEmpty()
                && nullToEmpty(request.entityTypes()).isEmpty()
                && nullToEmpty(request.relationTypes()).isEmpty()
                && (request.maxDepth() == null || request.maxDepth() == 1);
    }

    private void enrichPaperTitles(
            UUID actorId, UUID projectId, JsonNode node, Map<UUID, String> titles) {
        if (node.isObject()) {
            ObjectNode object = (ObjectNode) node;
            JsonNode paperId = object.get("paperId");
            if (paperId != null && paperId.isTextual() && !object.hasNonNull("paperTitle")) {
                try {
                    UUID id = UUID.fromString(paperId.asText());
                    String title =
                            titles.computeIfAbsent(
                                    id, key -> papers.get(actorId, projectId, key).title());
                    object.put("paperTitle", title);
                } catch (IllegalArgumentException ignored) {
                    // AI response validation owns malformed optional references.
                }
            }
            object.fields()
                    .forEachRemaining(
                            entry ->
                                    enrichPaperTitles(
                                            actorId, projectId, entry.getValue(), titles));
        } else if (node.isArray()) {
            node.forEach(value -> enrichPaperTitles(actorId, projectId, value, titles));
        }
    }
}
