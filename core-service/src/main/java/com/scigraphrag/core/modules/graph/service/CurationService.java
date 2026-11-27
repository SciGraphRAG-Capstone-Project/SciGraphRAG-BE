package com.scigraphrag.core.modules.graph.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.integration.ai.client.AiGraphClient;
import com.scigraphrag.core.integration.ai.dto.AiGraphDtos.CurationRequest;
import com.scigraphrag.core.modules.authorization.enums.ProjectPermissionCode;
import com.scigraphrag.core.modules.graph.dto.request.CurationActionRequest;
import com.scigraphrag.core.modules.graph.service.impl.CurationActionJpaRepository;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class CurationService {
    private final GraphAccessService access;
    private final CurationActionJpaRepository repository;
    private final AiGraphClient client;
    private final ObjectMapper mapper;
    private final Clock clock;

    public Result apply(
            UUID actorId,
            UUID projectId,
            UUID correlationId,
            String idempotencyKey,
            CurationActionRequest request) {
        var scope = access.require(actorId, projectId, ProjectPermissionCode.GRAPH_CURATE, true);
        boolean merge =
                request.actionType() == CurationActionRequest.ActionType.MERGE_EXISTING_ENTITIES;
        if (merge != (request.mergeTargetEntityId() != null)
                || request.targetId().equals(request.mergeTargetEntityId())) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    ErrorCode.VALIDATION_ERROR,
                    "Merge target is required only for distinct entity merge");
        }
        Map<String, Object> input = new TreeMap<>();
        input.put("buildId", scope.buildId());
        input.put("actionType", request.actionType());
        input.put("targetId", request.targetId());
        input.put("mergeTargetEntityId", request.mergeTargetEntityId());
        input.put("reason", request.reason().trim());
        String hash = hash(input);
        var reservation =
                repository.reserve(
                        UUID.randomUUID(),
                        projectId,
                        scope.buildId(),
                        scope.memberId(),
                        request.actionType().name(),
                        request.targetId(),
                        request.mergeTargetEntityId(),
                        request.reason().trim(),
                        idempotencyKey,
                        hash,
                        correlationId,
                        clock.instant());
        var action = reservation.action();
        if (!action.requestHash().equals(hash)) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.IDEMPOTENCY_CONFLICT,
                    "Idempotency key was already used for a different curation action");
        }
        if ("APPLIED".equals(action.status())) return new Result(action.id(), action.status());
        if (!reservation.executeProvider()) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.IDEMPOTENCY_CONFLICT,
                    "Curation action with this key is still being applied");
        }
        try {
            JsonNode data =
                    GraphDiscoveryService.requireData(
                            client.curate(
                                    new CurationRequest(
                                            correlationId,
                                            action.id(),
                                            idempotencyKey,
                                            projectId,
                                            actorId,
                                            scope.memberId(),
                                            scope.buildId(),
                                            request.actionType().name(),
                                            request.targetId(),
                                            request.mergeTargetEntityId(),
                                            request.reason().trim())));
            String status = data.path("status").asText();
            if (!action.id().toString().equals(data.path("actionId").asText())
                    || !("APPLIED".equals(status)
                            || "FAILED_VALIDATION".equals(status)
                            || "FAILED_APPLICATION".equals(status))) {
                throw new ApiException(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        ErrorCode.AI_SERVICE_UNAVAILABLE,
                        "AI curation result is incompatible with its action");
            }
            repository.finish(action.id(), status, clock.instant());
            return new Result(action.id(), status);
        } catch (RuntimeException failure) {
            repository.finish(action.id(), "FAILED_APPLICATION", clock.instant());
            if (failure instanceof ApiException api) throw api;
            throw AiGraphCallSupport.map(failure);
        }
    }

    private String hash(Object value) {
        try {
            byte[] bytes = mapper.writeValueAsBytes(value);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (JsonProcessingException | NoSuchAlgorithmException failure) {
            throw new IllegalStateException("Curation action could not be hashed", failure);
        }
    }

    public record Result(UUID actionId, String status) {}
}
