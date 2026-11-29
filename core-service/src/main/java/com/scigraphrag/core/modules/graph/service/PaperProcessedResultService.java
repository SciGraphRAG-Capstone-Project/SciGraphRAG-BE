package com.scigraphrag.core.modules.graph.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import jakarta.persistence.EntityManager;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Core transaction boundary for an AI-201 PAPER_PROCESSED event. */
@Service
@RequiredArgsConstructor
public class PaperProcessedResultService {
    private final EntityManager em;
    private final ObjectMapper mapper;
    private final Clock clock;

    @Transactional
    public boolean accept(byte[] body) {
        try {
            JsonNode event = mapper.readTree(body);
            requireFields(
                    event,
                    "messageId",
                    "messageType",
                    "schemaVersion",
                    "occurredAt",
                    "producer",
                    "correlationId",
                    "causationId",
                    "aggregateId",
                    "idempotencyKey",
                    "data");
            if (!"PAPER_PROCESSED".equals(text(event, "messageType"))
                    || event.required("schemaVersion").asInt() != 1
                    || !"ai-worker".equals(text(event, "producer"))) {
                throw invalid();
            }
            OffsetDateTime.parse(text(event, "occurredAt"));
            UUID messageId = uuid(event, "messageId");
            UUID correlationId = uuid(event, "correlationId");
            uuid(event, "causationId");
            UUID aggregateId = uuid(event, "aggregateId");
            if (text(event, "idempotencyKey").length() > 255) throw invalid();
            JsonNode data = event.required("data");
            requireFields(
                    data,
                    "projectId",
                    "jobId",
                    "paperId",
                    "sourceId",
                    "processingRunId",
                    "parseArtifact",
                    "chunkArtifact",
                    "sourceSha256",
                    "parseArtifactSha256",
                    "chunkArtifactSha256",
                    "conversionStatus",
                    "issueCodes");
            UUID projectId = uuid(data, "projectId");
            UUID jobId = uuid(data, "jobId");
            UUID paperId = uuid(data, "paperId");
            UUID sourceId = uuid(data, "sourceId");
            UUID runId = uuid(data, "processingRunId");
            if (!aggregateId.equals(runId)) throw invalid();
            String sourceHash = sha(data, "sourceSha256");
            JsonNode parse = data.required("parseArtifact");
            JsonNode chunks = data.required("chunkArtifact");
            requireFields(parse, "key", "sha256", "contentType", "sizeBytes");
            requireFields(chunks, "key", "sha256", "contentType", "sizeBytes");
            String prefix =
                    "projects/" + projectId + "/papers/" + paperId + "/processing/" + runId + "/";
            String parseKey = objectKey(parse, prefix, "parse-artifact.json");
            String chunkKey = objectKey(chunks, prefix, "chunk-artifact.json");
            String parseHash = sha(parse, "sha256");
            String chunkHash = sha(chunks, "sha256");
            sha(data, "parseArtifactSha256");
            sha(data, "chunkArtifactSha256");
            if (!"application/json".equals(text(parse, "contentType"))
                    || !"application/json".equals(text(chunks, "contentType"))
                    || parse.required("sizeBytes").asLong() <= 0
                    || chunks.required("sizeBytes").asLong() <= 0) throw invalid();
            String conversion = text(data, "conversionStatus");
            String status =
                    switch (conversion) {
                        case "success" -> "READY";
                        case "partial_success" -> "PARTIAL";
                        default -> throw invalid();
                    };
            JsonNode issues = data.required("issueCodes");
            if (!issues.isArray()) throw invalid();
            for (JsonNode issue : issues) {
                if (!issue.isTextual() || issue.asText().length() > 120) throw invalid();
            }
            String payloadHash = sha256(body);
            int claimed =
                    em.createNativeQuery(
                                    "INSERT INTO inbox_events (message_id, message_type, producer, schema_version, "
                                            + "payload_hash, status, received_at) VALUES (:messageId, 'PAPER_PROCESSED', "
                                            + "'ai-worker', 1, :hash, 'RECEIVED', now()) ON CONFLICT (message_id) DO NOTHING")
                            .setParameter("messageId", messageId)
                            .setParameter("hash", payloadHash)
                            .executeUpdate();
            if (claimed == 0) {
                String prior =
                        (String)
                                em.createNativeQuery(
                                                "SELECT payload_hash FROM inbox_events WHERE message_id = :messageId")
                                        .setParameter("messageId", messageId)
                                        .getSingleResult();
                if (!MessageDigest.isEqual(
                        payloadHash.getBytes(StandardCharsets.UTF_8),
                        prior.getBytes(StandardCharsets.UTF_8))) {
                    throw new ApiException(
                            HttpStatus.CONFLICT,
                            ErrorCode.IDEMPOTENCY_CONFLICT,
                            "Message identity conflicts with existing payload");
                }
                return false;
            }
            var rows =
                    em.createNativeQuery(
                                    "SELECT status, input_sha256 FROM paper_processing_runs "
                                            + "WHERE id = :runId AND project_id = :projectId AND paper_id = :paperId "
                                            + "AND source_id = :sourceId AND job_id = :jobId FOR UPDATE")
                            .setParameter("runId", runId)
                            .setParameter("projectId", projectId)
                            .setParameter("paperId", paperId)
                            .setParameter("sourceId", sourceId)
                            .setParameter("jobId", jobId)
                            .getResultList();
            if (rows.size() != 1) throw invalid();
            Object[] row = (Object[]) rows.getFirst();
            if (!sourceHash.equals(row[1])
                    || !("QUEUED".equals(row[0]) || "RUNNING".equals(row[0]))) throw invalid();
            int changed =
                    em.createNativeQuery(
                                    "UPDATE paper_processing_runs SET status = :status, "
                                            + "parse_artifact_key = :parseKey, parse_artifact_sha256 = :parseHash, "
                                            + "chunk_artifact_key = :chunkKey, chunk_artifact_sha256 = :chunkHash, "
                                            + "issue_codes = cast(:issues AS jsonb), completed_at = :now "
                                            + "WHERE id = :runId AND project_id = :projectId "
                                            + "AND status IN ('QUEUED', 'RUNNING')")
                            .setParameter("status", status)
                            .setParameter("parseKey", parseKey)
                            .setParameter("parseHash", parseHash)
                            .setParameter("chunkKey", chunkKey)
                            .setParameter("chunkHash", chunkHash)
                            .setParameter("issues", issues.toString())
                            .setParameter("now", clock.instant())
                            .setParameter("runId", runId)
                            .setParameter("projectId", projectId)
                            .executeUpdate();
            if (changed != 1) throw invalid();
            em.createNativeQuery(
                            "UPDATE project_papers SET status = :status "
                                    + "WHERE project_id = :projectId AND paper_id = :paperId "
                                    + "AND source_id = :sourceId AND linked = true")
                    .setParameter("status", status)
                    .setParameter("projectId", projectId)
                    .setParameter("paperId", paperId)
                    .setParameter("sourceId", sourceId)
                    .executeUpdate();
            em.createNativeQuery(
                            "UPDATE inbox_events SET status = 'PROCESSED', processed_at = now() "
                                    + "WHERE message_id = :messageId")
                    .setParameter("messageId", messageId)
                    .executeUpdate();
            em.createNativeQuery(
                            "INSERT INTO audit_events (id, project_id, action, target_type, "
                                    + "target_id, correlation_id, created_at) VALUES (:id, :projectId, "
                                    + "'PAPER_PROCESSED', 'PAPER_PROCESSING_RUN', :runId, :correlationId, :now)")
                    .setParameter("id", UUID.randomUUID())
                    .setParameter("projectId", projectId)
                    .setParameter("runId", runId)
                    .setParameter("correlationId", correlationId)
                    .setParameter("now", clock.instant())
                    .executeUpdate();
            return true;
        } catch (IllegalArgumentException | IOException ex) {
            throw invalid();
        }
    }

    private static UUID uuid(JsonNode node, String field) {
        return UUID.fromString(text(node, field));
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.required(field);
        if (!value.isTextual() || value.asText().isBlank()) throw invalid();
        return value.asText();
    }

    private static String sha(JsonNode node, String field) {
        String value = text(node, field);
        if (!value.matches("[0-9a-f]{64}")) throw invalid();
        return value;
    }

    private static String objectKey(JsonNode object, String prefix, String filename) {
        String key = text(object, "key");
        if (key.length() > 1024 || !key.equals(prefix + filename)) throw invalid();
        return key;
    }

    private static void requireFields(JsonNode node, String... expected) {
        if (!node.isObject()) throw invalid();
        Set<String> actual = new HashSet<>();
        node.fieldNames().forEachRemaining(actual::add);
        if (!actual.equals(Set.of(expected))) throw invalid();
    }

    private static String sha256(byte[] body) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static ApiException invalid() {
        return new ApiException(
                HttpStatus.CONFLICT,
                ErrorCode.PAPER_NOT_READY,
                "Paper processing result is incompatible with registered run");
    }
}
