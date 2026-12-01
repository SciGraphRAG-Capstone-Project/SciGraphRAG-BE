package com.scigraphrag.core.modules.paper.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.config.paper.PaperProcessingProperties;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class PaperProcessingCommandService {
    private final EntityManager em;
    private final ObjectMapper mapper;
    private final PaperProcessingProperties properties;
    private final Clock clock;

    @Transactional
    public UUID schedule(
            UUID projectId,
            UUID paperId,
            UUID sourceId,
            String sourceKey,
            String sourceSha256,
            long sourceSize,
            UUID correlationId) {
        return schedule(
                projectId,
                paperId,
                sourceId,
                sourceKey,
                sourceSha256,
                sourceSize,
                correlationId,
                null,
                null);
    }

    @Transactional
    public UUID schedule(
            UUID projectId,
            UUID paperId,
            UUID sourceId,
            String sourceKey,
            String sourceSha256,
            long sourceSize,
            UUID correlationId,
            UUID previousProcessingRunId,
            String requestIdempotencyKey) {
        UUID runId = UUID.randomUUID();
        UUID jobId = UUID.randomUUID();
        UUID messageId = UUID.randomUUID();
        String commandType = previousProcessingRunId == null ? "PROCESS_PAPER" : "REPROCESS_PAPER";
        var now = clock.instant();
        try {
            Map<String, Object> source = new LinkedHashMap<>();
            source.put("key", sourceKey);
            source.put("sha256", sourceSha256);
            source.put("contentType", "application/pdf");
            source.put("sizeBytes", sourceSize);
            Map<String, Object> limits = new LinkedHashMap<>();
            limits.put("maxFileSizeBytes", properties.maxFileSizeBytes());
            limits.put("maxPages", properties.maxPages());
            limits.put("timeoutSeconds", properties.timeoutSeconds());
            Map<String, Object> chunking = new LinkedHashMap<>();
            chunking.put("maxCharacters", properties.chunkMaxCharacters());
            chunking.put("minCharacters", properties.chunkMinCharacters());
            chunking.put("similarityThreshold", properties.semanticSimilarityThreshold());
            chunking.put("sourceLanguage", properties.sourceLanguage());
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("projectId", projectId);
            data.put("jobId", jobId);
            data.put("paperId", paperId);
            data.put("sourceId", sourceId);
            data.put("processingRunId", runId);
            data.put("configurationId", properties.configurationId());
            data.put("sourceObject", source);
            data.put("parseLimits", limits);
            data.put("chunking", chunking);
            data.put("previousProcessingRunId", previousProcessingRunId);
            Map<String, Object> envelope = new LinkedHashMap<>();
            envelope.put("messageId", messageId);
            envelope.put("messageType", commandType);
            envelope.put("schemaVersion", 1);
            envelope.put("occurredAt", now.toString());
            envelope.put("producer", "core-platform-service");
            envelope.put("correlationId", correlationId);
            envelope.put("causationId", null);
            envelope.put("aggregateId", runId);
            envelope.put(
                    "idempotencyKey",
                    (previousProcessingRunId == null ? "process:" : "reprocess:") + runId);
            envelope.put("data", data);
            String payload = mapper.writeValueAsString(envelope);
            var occurrence =
                    em.createNativeQuery(
                                    "SELECT id FROM project_papers WHERE project_id=:projectId "
                                            + "AND paper_id=:paperId AND source_id=:sourceId AND linked=true FOR UPDATE")
                            .setParameter("projectId", projectId)
                            .setParameter("paperId", paperId)
                            .setParameter("sourceId", sourceId)
                            .getResultList();
            if (occurrence.size() != 1) {
                throw new IllegalStateException("Paper source is not linked for processing");
            }
            em.createNativeQuery(
                            "INSERT INTO paper_processing_runs (id, project_id, paper_id, source_id, "
                                    + "job_id, configuration_id, input_sha256, status, created_at, "
                                    + "version_number, previous_processing_run_id, request_idempotency_key) "
                                    + "SELECT :id,:projectId,:paperId,:sourceId,:jobId,:config,:hash,'QUEUED',:now,"
                                    + "coalesce(max(version_number),0)+1,:previousRunId,:requestKey "
                                    + "FROM paper_processing_runs WHERE project_id=:projectId AND paper_id=:paperId")
                    .setParameter("id", runId)
                    .setParameter("projectId", projectId)
                    .setParameter("paperId", paperId)
                    .setParameter("sourceId", sourceId)
                    .setParameter("jobId", jobId)
                    .setParameter("config", properties.configurationId())
                    .setParameter("hash", sourceSha256)
                    .setParameter("previousRunId", previousProcessingRunId)
                    .setParameter("requestKey", requestIdempotencyKey)
                    .setParameter("now", now)
                    .executeUpdate();
            em.createNativeQuery(
                            "INSERT INTO outbox_events (id, event_id, aggregate_id, event_type, "
                                    + "schema_version, payload_json, status, created_at) VALUES "
                                    + "(:id, :eventId, :aggregateId, :eventType, 1, "
                                    + "cast(:payload AS jsonb), 'PENDING', :now)")
                    .setParameter("id", UUID.randomUUID())
                    .setParameter("eventId", messageId)
                    .setParameter("aggregateId", runId)
                    .setParameter("eventType", commandType)
                    .setParameter("payload", payload)
                    .setParameter("now", now)
                    .executeUpdate();
            return runId;
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Paper processing command serialization failed", ex);
        }
    }
}
