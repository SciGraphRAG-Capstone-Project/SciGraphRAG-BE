package com.scigraphrag.core.modules.graph.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.config.graph.GraphResearchProperties;
import com.scigraphrag.core.integration.ai.client.AiGraphClient;
import com.scigraphrag.core.integration.ai.dto.AiGraphDtos.*;
import com.scigraphrag.core.modules.authorization.enums.ProjectPermissionCode;
import com.scigraphrag.core.modules.graph.dto.request.GraphQaRequest;
import com.scigraphrag.core.modules.graph.dto.request.HiddenPathOverviewRequest;
import com.scigraphrag.core.modules.graph.dto.request.HiddenPathRequest;
import com.scigraphrag.core.modules.graph.service.impl.ResearchResultJpaRepository;
import com.scigraphrag.core.modules.paper.service.PaperLibraryService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class ResearchResultService {
    private final GraphAccessService access;
    private final ResearchResultJpaRepository repository;
    private final AiGraphClient client;
    private final GraphResearchProperties properties;
    private final PaperLibraryService papers;
    private final ObjectMapper mapper;
    private final Clock clock;

    public JsonNode ask(
            UUID actorId,
            UUID projectId,
            UUID correlationId,
            String idempotencyKey,
            GraphQaRequest request) {
        return ask(actorId, projectId, correlationId, idempotencyKey, request, List.of());
    }

    public JsonNode ask(
            UUID actorId,
            UUID projectId,
            UUID correlationId,
            String idempotencyKey,
            GraphQaRequest request,
            List<Map<String, Object>> conversationEvidence) {
        return ask(
                actorId,
                projectId,
                correlationId,
                idempotencyKey,
                request,
                conversationEvidence,
                "GRAPH",
                Map.of(),
                request.question());
    }

    public JsonNode ask(
            UUID actorId,
            UUID projectId,
            UUID correlationId,
            String idempotencyKey,
            GraphQaRequest request,
            List<Map<String, Object>> conversationEvidence,
            String mode,
            Map<String, Object> projectContext,
            String recordedQuestion) {
        var scope = access.require(actorId, projectId, ProjectPermissionCode.GRAPH_QA, false);
        Map<String, Object> hashInput = new TreeMap<>();
        hashInput.put("buildId", scope.buildId());
        hashInput.put("question", request.question());
        hashInput.put("retrievalPreference", preference(request));
        hashInput.put("maxEvidenceItems", evidenceLimit(request));
        hashInput.put("conversationEvidence", conversationEvidence);
        hashInput.put("mode", mode);
        hashInput.put("projectContext", projectContext);
        return execute(
                scope,
                correlationId,
                idempotencyKey,
                "SCIENTIFIC_QA",
                hashInput,
                resultId ->
                        client.qa(
                                new QaRequest(
                                        correlationId,
                                        resultId,
                                        idempotencyKey,
                                        projectId,
                                        actorId,
                                        scope.memberId(),
                                        scope.buildId(),
                                        request.question(),
                                        preference(request),
                                        evidenceLimit(request),
                                        conversationEvidence,
                                        mode,
                                        projectContext)),
                Map.of(
                        "question", recordedQuestion,
                        "mode", mode,
                        "generatedAt", clock.instant().toString()),
                "citations");
    }

    public JsonNode hiddenPaths(
            UUID actorId,
            UUID projectId,
            UUID correlationId,
            String idempotencyKey,
            HiddenPathRequest request) {
        var scope =
                access.require(
                        actorId,
                        projectId,
                        ProjectPermissionCode.GRAPH_HIDDEN_PATH_DISCOVER,
                        false);
        if (request.sourceEntityId().equals(request.targetEntityId())
                || request.maxHops() > properties.hiddenMaxHops()) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    ErrorCode.VALIDATION_ERROR,
                    "Hidden path request exceeds the configured research-v1 safety bound");
        }
        Map<String, Object> hashInput = new TreeMap<>();
        hashInput.put("buildId", scope.buildId());
        hashInput.put("sourceEntityId", request.sourceEntityId());
        hashInput.put("targetEntityId", request.targetEntityId());
        hashInput.put("maxHops", request.maxHops());
        hashInput.put("cursor", request.cursor());
        return execute(
                scope,
                correlationId,
                idempotencyKey,
                "HIDDEN_PATH",
                hashInput,
                resultId ->
                        client.hiddenPaths(
                                new com.scigraphrag.core.integration.ai.dto.AiGraphDtos
                                        .HiddenPathRequest(
                                        correlationId,
                                        resultId,
                                        idempotencyKey,
                                        projectId,
                                        actorId,
                                        scope.memberId(),
                                        scope.buildId(),
                                        request.sourceEntityId(),
                                        request.targetEntityId(),
                                        request.maxHops(),
                                        request.cursor(),
                                        properties.hiddenMaxPaths())),
                Map.of(),
                "paths");
    }

    public JsonNode hiddenPathOverview(
            UUID actorId,
            UUID projectId,
            UUID correlationId,
            String idempotencyKey,
            HiddenPathOverviewRequest request) {
        var scope =
                access.require(
                        actorId,
                        projectId,
                        ProjectPermissionCode.GRAPH_HIDDEN_PATH_DISCOVER,
                        false);
        if (request.maxHops() > properties.hiddenMaxHops()) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    ErrorCode.VALIDATION_ERROR,
                    "Hidden path overview exceeds the configured traversal safety bound");
        }
        Map<String, Object> hashInput = new TreeMap<>();
        hashInput.put("buildId", scope.buildId());
        hashInput.put("maxHops", request.maxHops());
        hashInput.put("cursor", request.cursor());
        return execute(
                scope,
                correlationId,
                idempotencyKey,
                "HIDDEN_PATH",
                hashInput,
                resultId ->
                        client.hiddenPathOverview(
                                new com.scigraphrag.core.integration.ai.dto.AiGraphDtos
                                        .HiddenPathOverviewRequest(
                                        correlationId,
                                        resultId,
                                        idempotencyKey,
                                        projectId,
                                        actorId,
                                        scope.memberId(),
                                        scope.buildId(),
                                        request.maxHops(),
                                        request.cursor(),
                                        properties.hiddenOverviewMaxPaths())),
                Map.of(),
                "paths");
    }

    private JsonNode execute(
            GraphAccessService.Access scope,
            UUID correlationId,
            String key,
            String type,
            Map<String, Object> hashInput,
            ProviderCall provider,
            Map<String, Object> resultMetadata,
            String requiredCollection) {
        String requestHash = hash(hashInput);
        UUID candidateId = UUID.randomUUID();
        var reservation =
                repository.reserve(
                        candidateId,
                        scope.projectId(),
                        scope.buildId(),
                        scope.memberId(),
                        type,
                        key,
                        requestHash,
                        clock.instant(),
                        clock.instant().plus(properties.resultRetention()));
        var snapshot = reservation.snapshot();
        if (!snapshot.requestHash().equals(requestHash)) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.IDEMPOTENCY_CONFLICT,
                    "Idempotency key was already used for a different graph request");
        }
        if ("COMPLETED".equals(snapshot.status())) return parse(snapshot.payload());
        if (!reservation.executeProvider()) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.IDEMPOTENCY_CONFLICT,
                    "Graph request with this idempotency key is still in progress");
        }
        try {
            Envelope response = provider.call(snapshot.id());
            JsonNode data = GraphDiscoveryService.requireData(response);
            if (data instanceof ObjectNode object) {
                resultMetadata.forEach(
                        (name, value) -> object.set(name, mapper.valueToTree(value)));
                enrichPaperTitles(scope, object);
            }
            if (!snapshot.id().toString().equals(data.path("resultId").asText())
                    || !scope.buildId().toString().equals(data.path("buildId").asText())
                    || !data.path(requiredCollection).isArray()
                    || !data.path("outcome").isTextual()) {
                throw new ApiException(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        ErrorCode.AI_SERVICE_UNAVAILABLE,
                        "AI research result is incompatible with its reservation");
            }
            String payload = mapper.writeValueAsString(data);
            return parse(
                    repository
                            .complete(snapshot.id(), payload, sha256(payload), clock.instant())
                            .payload());
        } catch (JsonProcessingException failure) {
            repository.fail(snapshot.id(), "INVALID_PROVIDER_RESPONSE", clock.instant());
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    ErrorCode.AI_SERVICE_UNAVAILABLE,
                    "AI research result could not be persisted");
        } catch (RuntimeException failure) {
            repository.fail(snapshot.id(), "AI_PROVIDER_FAILURE", clock.instant());
            if (failure instanceof ApiException api) throw api;
            throw AiGraphCallSupport.map(failure);
        }
    }

    private void enrichPaperTitles(GraphAccessService.Access scope, JsonNode root) {
        Map<UUID, String> titles = new java.util.HashMap<>();
        collectPaperTitles(scope, root, titles);
    }

    private void collectPaperTitles(
            GraphAccessService.Access scope, JsonNode node, Map<UUID, String> titles) {
        if (node.isObject()) {
            ObjectNode object = (ObjectNode) node;
            JsonNode paperId = object.get("paperId");
            if (paperId != null && paperId.isTextual() && !object.hasNonNull("paperTitle")) {
                try {
                    UUID id = UUID.fromString(paperId.asText());
                    String title =
                            titles.computeIfAbsent(
                                    id,
                                    key ->
                                            papers.get(scope.userId(), scope.projectId(), key)
                                                    .title());
                    object.put("paperTitle", title);
                } catch (IllegalArgumentException ignored) {
                    // Provider validation owns malformed optional references.
                }
            }
            object.fields()
                    .forEachRemaining(entry -> collectPaperTitles(scope, entry.getValue(), titles));
        } else if (node.isArray()) {
            node.forEach(value -> collectPaperTitles(scope, value, titles));
        }
    }

    private JsonNode parse(String payload) {
        try {
            return mapper.readTree(payload);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Stored research result is invalid", failure);
        }
    }

    private String hash(Object value) {
        try {
            return sha256(mapper.writeValueAsString(value));
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Graph request could not be hashed", failure);
        }
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static String preference(GraphQaRequest request) {
        return request.retrievalPreference() == null
                ? "AUTO"
                : request.retrievalPreference().name();
    }

    private static int evidenceLimit(GraphQaRequest request) {
        return request.maxEvidenceItems() == null ? 20 : request.maxEvidenceItems();
    }

    @FunctionalInterface
    private interface ProviderCall {
        Envelope call(UUID resultId);
    }
}
