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
import java.time.DateTimeException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class PaperProcessingFailedResultService {
    private static final Set<String> ENVELOPE_FIELDS =
            Set.of(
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
    private static final Set<String> DATA_FIELDS =
            Set.of(
                    "projectId",
                    "jobId",
                    "paperId",
                    "sourceId",
                    "processingRunId",
                    "code",
                    "detail",
                    "retryable");

    private final EntityManager em;
    private final ObjectMapper mapper;

    @Transactional
    public boolean accept(byte[] body) {
        try {
            JsonNode event = mapper.readTree(body);
            exactFields(event, ENVELOPE_FIELDS);
            if (!"OPERATION_FAILED".equals(text(event, "messageType"))
                    || event.required("schemaVersion").asInt() != 1
                    || !"ai-worker".equals(text(event, "producer"))) throw incompatible();
            Instant.parse(text(event, "occurredAt"));
            UUID messageId = uuid(event, "messageId");
            UUID correlationId = uuid(event, "correlationId");
            uuid(event, "causationId");
            UUID aggregateId = uuid(event, "aggregateId");
            String key = text(event, "idempotencyKey");
            if (key.length() > 255) throw incompatible();
            JsonNode data = event.required("data");
            exactFields(data, DATA_FIELDS);
            UUID projectId = uuid(data, "projectId");
            UUID jobId = uuid(data, "jobId");
            UUID paperId = uuid(data, "paperId");
            UUID sourceId = uuid(data, "sourceId");
            UUID runId = uuid(data, "processingRunId");
            String code = text(data, "code");
            String detail = text(data, "detail");
            if (!aggregateId.equals(runId)
                    || code.length() > 120
                    || detail.length() > 500
                    || !data.required("retryable").isBoolean()
                    || data.required("retryable").asBoolean()) throw incompatible();

            String hash = sha256(body);
            int claimed =
                    em.createNativeQuery(
                                    "INSERT INTO inbox_events (message_id, message_type, producer, schema_version, "
                                            + "payload_hash, status, received_at) VALUES (:id, 'OPERATION_FAILED', "
                                            + "'ai-worker', 1, :hash, 'RECEIVED', now()) "
                                            + "ON CONFLICT (message_id) DO NOTHING")
                            .setParameter("id", messageId)
                            .setParameter("hash", hash)
                            .executeUpdate();
            if (claimed == 0) {
                String prior =
                        (String)
                                em.createNativeQuery(
                                                "SELECT payload_hash FROM inbox_events WHERE message_id=:id")
                                        .setParameter("id", messageId)
                                        .getSingleResult();
                if (!MessageDigest.isEqual(
                        hash.getBytes(StandardCharsets.UTF_8),
                        prior.getBytes(StandardCharsets.UTF_8))) {
                    throw new ApiException(
                            HttpStatus.CONFLICT,
                            ErrorCode.IDEMPOTENCY_CONFLICT,
                            "Message identity conflicts with existing payload");
                }
                return false;
            }
            int updated =
                    em.createNativeQuery(
                                    "UPDATE paper_processing_runs SET status='FAILED', "
                                            + "issue_codes=jsonb_build_array(:code), completed_at=now() "
                                            + "WHERE id=:runId AND project_id=:projectId AND paper_id=:paperId "
                                            + "AND source_id=:sourceId AND job_id=:jobId "
                                            + "AND status IN ('QUEUED','RUNNING')")
                            .setParameter("code", code)
                            .setParameter("runId", runId)
                            .setParameter("projectId", projectId)
                            .setParameter("paperId", paperId)
                            .setParameter("sourceId", sourceId)
                            .setParameter("jobId", jobId)
                            .executeUpdate();
            if (updated != 1) throw incompatible();
            em.createNativeQuery(
                            "UPDATE project_papers SET status='FAILED' "
                                    + "WHERE project_id=:projectId AND paper_id=:paperId "
                                    + "AND source_id=:sourceId AND linked=true")
                    .setParameter("projectId", projectId)
                    .setParameter("paperId", paperId)
                    .setParameter("sourceId", sourceId)
                    .executeUpdate();
            em.createNativeQuery(
                            "UPDATE inbox_events SET status='PROCESSED', processed_at=now() "
                                    + "WHERE message_id=:id")
                    .setParameter("id", messageId)
                    .executeUpdate();
            em.createNativeQuery(
                            "INSERT INTO audit_events (id, project_id, action, target_type, target_id, "
                                    + "correlation_id, reason, created_at) VALUES (:id, :projectId, "
                                    + "'PAPER_PROCESSING_FAILED', 'PAPER_PROCESSING_RUN', :runId, "
                                    + ":correlationId, :reason, now())")
                    .setParameter("id", UUID.randomUUID())
                    .setParameter("projectId", projectId)
                    .setParameter("runId", runId)
                    .setParameter("correlationId", correlationId)
                    .setParameter("reason", code)
                    .executeUpdate();
            return true;
        } catch (IOException | IllegalArgumentException | DateTimeException ex) {
            throw incompatible();
        }
    }

    private static void exactFields(JsonNode node, Set<String> expected) {
        if (!node.isObject()) throw incompatible();
        Set<String> actual = new java.util.HashSet<>();
        node.fieldNames().forEachRemaining(actual::add);
        if (!actual.equals(expected)) throw incompatible();
    }

    private static UUID uuid(JsonNode node, String field) {
        return UUID.fromString(text(node, field));
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.required(field);
        if (!value.isTextual() || value.asText().isBlank()) throw incompatible();
        return value.asText();
    }

    private static String sha256(byte[] body) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static ApiException incompatible() {
        return new ApiException(
                HttpStatus.CONFLICT,
                ErrorCode.BUILD_VERSION_CONFLICT,
                "Paper processing failure is incompatible with current lineage");
    }
}
