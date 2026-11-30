package com.scigraphrag.core.modules.graph.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.integration.ai.client.AiGraphClient;
import com.scigraphrag.core.integration.ai.dto.AiGraphDtos.FindingValidityRequest;
import com.scigraphrag.core.modules.authorization.enums.ProjectPermissionCode;
import com.scigraphrag.core.modules.graph.dto.request.SaveResearchFindingRequest;
import com.scigraphrag.core.modules.graph.service.impl.ResearchFindingJpaRepository;
import com.scigraphrag.core.modules.graph.service.impl.ResearchResultJpaRepository;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class ResearchFindingService {
    private final GraphAccessService access;
    private final ResearchResultJpaRepository results;
    private final ResearchFindingJpaRepository findings;
    private final AiGraphClient client;
    private final ObjectMapper mapper;
    private final Clock clock;

    public Finding save(
            UUID actorId,
            UUID projectId,
            UUID correlationId,
            String idempotencyKey,
            SaveResearchFindingRequest request) {
        var scope = access.require(actorId, projectId, ProjectPermissionCode.FINDING_MANAGE, true);
        var result =
                results.completed(
                        projectId, request.resultReferenceId(), request.resultType().name());
        if (result == null || !scope.buildId().equals(result.buildId())) {
            throw new ApiException(
                    HttpStatus.NOT_FOUND,
                    ErrorCode.RESOURCE_NOT_FOUND,
                    "Research result is unavailable for the active build");
        }
        String selectionKey = selectionKey(request);
        JsonNode selectedSnapshot = selectedSnapshot(parse(result.payload()), request);
        String snapshotJson = serialize(selectedSnapshot);
        String snapshotHash = hash(selectedSnapshot);
        Map<String, Object> requestIdentity = new TreeMap<>();
        requestIdentity.put("resultId", result.id());
        requestIdentity.put("resultType", request.resultType());
        requestIdentity.put("title", request.title());
        requestIdentity.put("pathRank", request.pathRank());
        String requestHash = hash(requestIdentity);
        var stored =
                findings.save(
                        UUID.randomUUID(),
                        projectId,
                        result.buildId(),
                        scope.memberId(),
                        result.id(),
                        result.type(),
                        request.title(),
                        snapshotJson,
                        snapshotHash,
                        selectionKey,
                        idempotencyKey,
                        requestHash,
                        correlationId,
                        clock.instant());
        if (!stored.requestHash().equals(requestHash)) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.IDEMPOTENCY_CONFLICT,
                    "Finding idempotency key or result was already used differently");
        }
        return map(stored);
    }

    private static String selectionKey(SaveResearchFindingRequest request) {
        if (request.resultType() == SaveResearchFindingRequest.ResultType.SCIENTIFIC_QA) {
            if (request.pathRank() != null) throw invalidSelection();
            return "FULL_RESULT";
        }
        if (request.pathRank() == null) throw invalidSelection();
        return "PATH_RANK:" + request.pathRank();
    }

    private JsonNode selectedSnapshot(JsonNode payload, SaveResearchFindingRequest request) {
        if (request.resultType() != SaveResearchFindingRequest.ResultType.HIDDEN_PATH)
            return payload;
        JsonNode selected = null;
        for (JsonNode path : payload.path("paths")) {
            if (path.path("rank").asInt(-1) == request.pathRank()) {
                selected = path;
                break;
            }
        }
        if (selected == null) {
            throw new ApiException(
                    HttpStatus.NOT_FOUND,
                    ErrorCode.RESOURCE_NOT_FOUND,
                    "The selected hidden connection path is unavailable in this result");
        }
        ObjectNode snapshot = payload.deepCopy();
        ArrayNode paths = mapper.createArrayNode();
        paths.add(selected.deepCopy());
        snapshot.set("paths", paths);
        snapshot.put("selectedPathRank", request.pathRank());
        return snapshot;
    }

    private static ApiException invalidSelection() {
        return new ApiException(
                HttpStatus.UNPROCESSABLE_ENTITY,
                ErrorCode.VALIDATION_ERROR,
                "pathRank is required only when saving a hidden connection path");
    }

    public Page list(UUID actorId, UUID projectId, int page, int size) {
        access.require(actorId, projectId, ProjectPermissionCode.FINDING_VIEW, false);
        long total = findings.count(projectId);
        int pages = (int) ((total + size - 1) / size);
        return new Page(
                findings.list(projectId, page, size).stream().map(this::map).toList(),
                new PageMetadata(page, size, total, pages, page == 0, page >= pages - 1));
    }

    public Finding get(UUID actorId, UUID projectId, UUID correlationId, UUID findingId) {
        access.require(actorId, projectId, ProjectPermissionCode.FINDING_VIEW, false);
        var stored = findings.get(projectId, findingId);
        if (stored == null) {
            throw new ApiException(
                    HttpStatus.NOT_FOUND,
                    ErrorCode.RESOURCE_NOT_FOUND,
                    "Research Finding was not found");
        }
        JsonNode snapshot = parse(stored.snapshot());
        if ("SCIENTIFIC_QA".equals(stored.resultType())
                && "PROJECT".equals(snapshot.path("mode").asText())) {
            return map(stored);
        }
        String validity;
        Instant checkedAt;
        String error = null;
        try {
            JsonNode data =
                    GraphDiscoveryService.requireData(
                            client.validateFinding(
                                    new FindingValidityRequest(
                                            correlationId,
                                            stored.id(),
                                            projectId,
                                            stored.buildId(),
                                            stored.snapshotHash(),
                                            references(snapshot, "assertionId"),
                                            references(snapshot, "evidenceUnitId"))));
            validity = data.path("currentValidity").asText();
            checkedAt = Instant.parse(data.path("checkedAt").asText());
            if (!stored.id().toString().equals(data.path("findingId").asText())
                    || !("STILL_SUPPORTED".equals(validity)
                            || "NO_LONGER_SUPPORTED".equals(validity)
                            || "UNABLE_TO_VERIFY".equals(validity))) {
                throw new IllegalArgumentException("incompatible validity response");
            }
        } catch (RuntimeException failure) {
            validity = "UNABLE_TO_VERIFY";
            checkedAt = clock.instant();
            error = "CURRENT_VALIDITY_UNAVAILABLE";
        }
        findings.updateValidity(projectId, findingId, validity, checkedAt, error);
        return map(findings.get(projectId, findingId));
    }

    private Finding map(ResearchFindingJpaRepository.Finding value) {
        return new Finding(
                value.id(),
                value.projectId(),
                value.resultType(),
                value.title(),
                publicSnapshot(value.snapshot()),
                value.currentValidity(),
                value.validityCheckedAt(),
                value.createdAt(),
                value.creatorDisplayName(),
                value.creatorEmail());
    }

    private Object publicSnapshot(String json) {
        return mapper.convertValue(parse(json), Object.class);
    }

    private JsonNode parse(String json) {
        try {
            return mapper.readTree(json);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Stored finding snapshot is invalid", failure);
        }
    }

    private String serialize(JsonNode value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Finding snapshot could not be serialized", failure);
        }
    }

    private static List<UUID> references(JsonNode node, String field) {
        LinkedHashSet<UUID> values = new LinkedHashSet<>();
        collect(node, field, values);
        return List.copyOf(values);
    }

    private static void collect(JsonNode node, String field, java.util.Set<UUID> values) {
        if (node.isObject()) {
            node.fields()
                    .forEachRemaining(
                            entry -> {
                                if (field.equals(entry.getKey()) && entry.getValue().isTextual()) {
                                    try {
                                        values.add(UUID.fromString(entry.getValue().asText()));
                                    } catch (IllegalArgumentException ignored) {
                                        // Provider schema validation owns malformed optional
                                        // reference rejection.
                                    }
                                }
                                collect(entry.getValue(), field, values);
                            });
        } else if (node.isArray()) {
            node.forEach(value -> collect(value, field, values));
        }
    }

    private String hash(Object value) {
        try {
            return HexFormat.of()
                    .formatHex(
                            MessageDigest.getInstance("SHA-256")
                                    .digest(mapper.writeValueAsBytes(value)));
        } catch (JsonProcessingException | NoSuchAlgorithmException failure) {
            throw new IllegalStateException("Finding request could not be hashed", failure);
        }
    }

    public record Finding(
            UUID findingId,
            UUID projectId,
            String resultType,
            String title,
            Object snapshot,
            String currentValidity,
            Instant validityCheckedAt,
            Instant createdAt,
            String savedByName,
            String savedByEmail) {}

    public record PageMetadata(
            int page, int size, long totalElements, int totalPages, boolean first, boolean last) {}

    public record Page(List<Finding> items, PageMetadata page) {}
}
