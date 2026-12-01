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
import java.util.HexFormat;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Core business boundary for versioned graph build result events. */
@Service
@RequiredArgsConstructor
public class GraphBuildResultService {
    private final EntityManager em;
    private final ObjectMapper mapper;
    private final GraphActivationService activation;

    @Transactional
    public boolean started(byte[] body) {
        try {
            JsonNode event = mapper.readTree(body);
            if (!"GRAPH_BUILD_STARTED".equals(text(event, "messageType"))
                    || event.required("schemaVersion").asInt() != 1
                    || !"ai-worker".equals(text(event, "producer"))) throw incompatible();
            UUID messageId = uuid(event, "messageId");
            UUID projectId = uuid(event.required("data"), "projectId");
            UUID jobId = uuid(event.required("data"), "jobId");
            UUID buildId = uuid(event.required("data"), "buildId");
            String hash = text(event.required("data"), "manifestHash");
            em.createNativeQuery("SELECT id FROM projects WHERE id=:projectId FOR UPDATE")
                    .setParameter("projectId", projectId)
                    .getSingleResult();
            int claimed =
                    em.createNativeQuery(
                                    "INSERT INTO inbox_events "
                                            + "(message_id,message_type,producer,schema_version,payload_hash,status,received_at) "
                                            + "VALUES (:id,'GRAPH_BUILD_STARTED','ai-worker',1,:hash,'RECEIVED',now()) "
                                            + "ON CONFLICT (message_id) DO NOTHING")
                            .setParameter("id", messageId)
                            .setParameter("hash", sha256(body))
                            .executeUpdate();
            if (claimed == 0) {
                String currentHash = sha256(body);
                String priorHash =
                        (String)
                                em.createNativeQuery(
                                                "SELECT payload_hash FROM inbox_events WHERE message_id=:id")
                                        .setParameter("id", messageId)
                                        .getSingleResult();
                if (!MessageDigest.isEqual(
                        currentHash.getBytes(StandardCharsets.UTF_8),
                        priorHash.getBytes(StandardCharsets.UTF_8))) {
                    throw new ApiException(
                            HttpStatus.CONFLICT,
                            ErrorCode.IDEMPOTENCY_CONFLICT,
                            "Message identity conflicts with existing payload");
                }
                return false;
            }
            var rows =
                    em.createNativeQuery(
                                    "SELECT b.status,b.ai_job_id,b.manifest_hash FROM graph_builds b "
                                            + "WHERE b.id=:buildId AND b.project_id=:projectId FOR UPDATE")
                            .setParameter("buildId", buildId)
                            .setParameter("projectId", projectId)
                            .getResultList();
            if (rows.size() != 1) throw incompatible();
            Object[] row = (Object[]) rows.getFirst();
            if (!jobId.equals(row[1]) || !hash.equals(row[2]) || !hash.matches("[0-9a-f]{64}"))
                throw incompatible();
            if ("QUEUED".equals(row[0])) {
                em.createNativeQuery("UPDATE graph_builds SET status='RUNNING' WHERE id=:id")
                        .setParameter("id", buildId)
                        .executeUpdate();
                em.createNativeQuery(
                                "UPDATE ai_jobs SET status='RUNNING',updated_at=now() WHERE id=:id")
                        .setParameter("id", jobId)
                        .executeUpdate();
                em.createNativeQuery(
                                "INSERT INTO graph_build_status_history "
                                        + "(id,project_id,graph_build_id,status,entered_at) "
                                        + "VALUES (:eventId,:projectId,:buildId,'RUNNING',now())")
                        .setParameter("eventId", UUID.randomUUID())
                        .setParameter("projectId", projectId)
                        .setParameter("buildId", buildId)
                        .executeUpdate();
            }
            em.createNativeQuery(
                            "UPDATE inbox_events SET status='PROCESSED',processed_at=now() WHERE message_id=:id")
                    .setParameter("id", messageId)
                    .executeUpdate();
            return true;
        } catch (IOException | IllegalArgumentException error) {
            throw incompatible();
        }
    }

    @Transactional
    public boolean accept(byte[] body) {
        try {
            JsonNode event = mapper.readTree(body);
            String type = text(event, "messageType");
            if (!("GRAPH_BUILT".equals(type) || "OPERATION_FAILED".equals(type))
                    || event.required("schemaVersion").asInt() != 1
                    || !"ai-worker".equals(text(event, "producer"))) throw incompatible();
            UUID messageId = uuid(event, "messageId");
            UUID correlationId = uuid(event, "correlationId");
            UUID aggregateId = uuid(event, "aggregateId");
            JsonNode data = event.required("data");
            UUID projectId = uuid(data, "projectId");
            UUID jobId = uuid(data, "jobId");
            UUID buildId = uuid(data, "buildId");
            String manifestHash = text(data, "manifestHash");
            if (!aggregateId.equals(buildId) || !manifestHash.matches("[0-9a-f]{64}"))
                throw incompatible();

            GraphActivationService.GateResult gates = null;
            String failureCode = null;
            if ("GRAPH_BUILT".equals(type)) {
                gates =
                        new GraphActivationService.GateResult(
                                gate(data, "artifactGatePassed"),
                                        gate(data, "scientificGatePassed"),
                                gate(data, "integrityGatePassed"),
                                        gate(data, "retrievalReadinessGatePassed"));
                if (!data.required("qualitySummary").isObject()) throw incompatible();
            } else {
                failureCode = text(data, "failureCode");
                if (failureCode.length() > 120) throw incompatible();
            }

            // Project lock orders this transition with activation and other candidate results.
            var projects =
                    em.createNativeQuery("SELECT id FROM projects WHERE id = :projectId FOR UPDATE")
                            .setParameter("projectId", projectId)
                            .getResultList();
            if (projects.size() != 1) throw incompatible();
            String payloadHash = sha256(body);
            int claimed =
                    em.createNativeQuery(
                                    "INSERT INTO inbox_events (message_id, message_type, producer, schema_version, "
                                            + "payload_hash, status, received_at) VALUES (:id, :type, 'ai-worker', "
                                            + "1, :hash, 'RECEIVED', now()) ON CONFLICT (message_id) DO NOTHING")
                            .setParameter("id", messageId)
                            .setParameter("type", type)
                            .setParameter("hash", payloadHash)
                            .executeUpdate();
            if (claimed == 0) {
                String prior =
                        (String)
                                em.createNativeQuery(
                                                "SELECT payload_hash FROM inbox_events WHERE message_id = :id")
                                        .setParameter("id", messageId)
                                        .getSingleResult();
                if (!MessageDigest.isEqual(
                        payloadHash.getBytes(StandardCharsets.UTF_8),
                        prior.getBytes(StandardCharsets.UTF_8))) {
                    throw new ApiException(
                            HttpStatus.CONFLICT,
                            ErrorCode.IDEMPOTENCY_CONFLICT,
                            "Message identity conflicts with existing payload");
                }
                var existingBuild =
                        em.createNativeQuery(
                                        "SELECT status, ai_job_id, manifest_hash FROM graph_builds "
                                                + "WHERE id=:buildId AND project_id=:projectId FOR UPDATE")
                                .setParameter("buildId", buildId)
                                .setParameter("projectId", projectId)
                                .getResultList();
                if (existingBuild.size() == 1) {
                    Object[] existing = (Object[]) existingBuild.getFirst();
                    if ("VALIDATING".equals(existing[0])
                            && jobId.equals(existing[1])
                            && manifestHash.equals(existing[2])) {
                        scheduleActivation(projectId, buildId, jobId, manifestHash, gates);
                    }
                }
                return false;
            }
            var rows =
                    em.createNativeQuery(
                                    "SELECT status, ai_job_id, manifest_hash FROM graph_builds "
                                            + "WHERE id = :buildId AND project_id = :projectId FOR UPDATE")
                            .setParameter("buildId", buildId)
                            .setParameter("projectId", projectId)
                            .getResultList();
            if (rows.size() != 1) throw incompatible();
            Object[] row = (Object[]) rows.getFirst();
            if (!jobId.equals(row[1])
                    || !manifestHash.equals(row[2])
                    || !("QUEUED".equals(row[0])
                            || "RUNNING".equals(row[0])
                            || "VALIDATING".equals(row[0]))) throw incompatible();
            if (!"VALIDATING".equals(row[0])) {
                em.createNativeQuery(
                                "UPDATE graph_builds SET status = 'VALIDATING' "
                                        + "WHERE id = :buildId AND project_id = :projectId")
                        .setParameter("buildId", buildId)
                        .setParameter("projectId", projectId)
                        .executeUpdate();
                em.createNativeQuery(
                                "INSERT INTO graph_build_status_history "
                                        + "(id,project_id,graph_build_id,status,entered_at) "
                                        + "VALUES (:id,:projectId,:buildId,'VALIDATING',now())")
                        .setParameter("id", UUID.randomUUID())
                        .setParameter("projectId", projectId)
                        .setParameter("buildId", buildId)
                        .executeUpdate();
                em.flush();
            }
            if ("GRAPH_BUILT".equals(type)) {
                em.createNativeQuery(
                                "UPDATE graph_builds SET quality_summary = cast(:summary AS jsonb) "
                                        + "WHERE id = :buildId AND project_id = :projectId")
                        .setParameter("summary", data.required("qualitySummary").toString())
                        .setParameter("buildId", buildId)
                        .setParameter("projectId", projectId)
                        .executeUpdate();
            }
            if (failureCode != null) {
                em.createNativeQuery(
                                "UPDATE ai_jobs SET failure_code = :code "
                                        + "WHERE id = :jobId AND project_id = :projectId")
                        .setParameter("code", failureCode)
                        .setParameter("jobId", jobId)
                        .setParameter("projectId", projectId)
                        .executeUpdate();
            }
            em.createNativeQuery(
                            "UPDATE inbox_events SET status = 'PROCESSED', processed_at = now() "
                                    + "WHERE message_id = :id")
                    .setParameter("id", messageId)
                    .executeUpdate();
            em.createNativeQuery(
                            "INSERT INTO audit_events (id, project_id, action, target_type, "
                                    + "target_id, correlation_id, created_at) VALUES (:id, :projectId, "
                                    + ":action, 'GRAPH_BUILD', :buildId, :correlationId, now())")
                    .setParameter("id", UUID.randomUUID())
                    .setParameter("projectId", projectId)
                    .setParameter(
                            "action",
                            failureCode == null ? "GRAPH_BUILD_VALIDATING" : "GRAPH_BUILD_FAILED")
                    .setParameter("buildId", buildId)
                    .setParameter("correlationId", correlationId)
                    .executeUpdate();
            scheduleActivation(projectId, buildId, jobId, manifestHash, gates);
            return true;
        } catch (IOException | IllegalArgumentException ex) {
            throw incompatible();
        }
    }

    private void scheduleActivation(
            UUID projectId,
            UUID buildId,
            UUID jobId,
            String manifestHash,
            GraphActivationService.GateResult gates) {
        Runnable activateAfterValidationCommit =
                () -> activation.applyResult(projectId, buildId, jobId, manifestHash, gates);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            activateAfterValidationCommit.run();
                        }
                    });
        } else {
            activateAfterValidationCommit.run();
        }
    }

    private static boolean gate(JsonNode data, String field) {
        JsonNode value = data.required(field);
        if (!value.isBoolean()) throw incompatible();
        return value.asBoolean();
    }

    private static UUID uuid(JsonNode node, String field) {
        return UUID.fromString(text(node, field));
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.required(field);
        if (!value.isTextual() || value.asText().isBlank()) throw incompatible();
        return value.asText();
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static ApiException incompatible() {
        return new ApiException(
                HttpStatus.CONFLICT,
                ErrorCode.BUILD_VERSION_CONFLICT,
                "Build result is incompatible with candidate lineage or gates");
    }
}
