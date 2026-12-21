package com.scigraphrag.core.modules.graph.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.graph.service.impl.GraphBuildCandidateJpaRepository;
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
import org.springframework.transaction.annotation.Transactional;

/** Commits an already-written immutable manifest and build command atomically. */
@Service
@RequiredArgsConstructor
public class GraphBuildCandidateService {
    private final GraphBuildCandidateJpaRepository repository;
    private final GraphBuildInputService inputs;
    private final ObjectMapper mapper;
    private final Clock clock;

    @Transactional
    public Candidate commit(
            UUID actorId,
            UUID projectId,
            String idempotencyKey,
            List<UUID> paperIds,
            String mode,
            String pipelineConfigId,
            UUID releaseId,
            UUID buildId,
            UUID jobId,
            UUID correlationId,
            List<GraphBuildInputService.SourceInput> frozenInputs,
            GraphBuildManifestService.Manifest manifest) {
        return commit(
                actorId,
                projectId,
                idempotencyKey,
                paperIds,
                mode,
                pipelineConfigId,
                releaseId,
                buildId,
                jobId,
                correlationId,
                frozenInputs,
                manifest,
                null);
    }

    @Transactional
    public Candidate commit(
            UUID actorId,
            UUID projectId,
            String idempotencyKey,
            List<UUID> paperIds,
            String mode,
            String pipelineConfigId,
            UUID releaseId,
            UUID buildId,
            UUID jobId,
            UUID correlationId,
            List<GraphBuildInputService.SourceInput> frozenInputs,
            GraphBuildManifestService.Manifest manifest,
            UUID reuseArtifactFromBuildId) {
        if (actorId == null
                || projectId == null
                || idempotencyKey == null
                || idempotencyKey.isBlank()
                || idempotencyKey.length() > 200
                || paperIds == null
                || paperIds.isEmpty()
                || paperIds.stream().anyMatch(java.util.Objects::isNull)
                || paperIds.stream().distinct().count() != paperIds.size()
                || !("BUILD".equals(mode) || "REBUILD".equals(mode))
                || pipelineConfigId == null
                || pipelineConfigId.isBlank()
                || releaseId == null
                || buildId == null
                || jobId == null
                || correlationId == null
                || frozenInputs == null
                || manifest == null) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR, "Invalid build request");
        }
        inputs.authorize(actorId, projectId);
        if (!repository.lockProject(projectId)) {
            throw new ApiException(
                    HttpStatus.NOT_FOUND, ErrorCode.RESOURCE_NOT_FOUND, "Project does not exist");
        }
        var project = inputs.authorize(actorId, projectId);
        UUID memberId = project.currentMembership().id();
        String requestHash =
                requestHash(
                        actorId,
                        projectId,
                        paperIds,
                        mode,
                        pipelineConfigId,
                        reuseArtifactFromBuildId);
        var prior = repository.prior(projectId, idempotencyKey);
        if (prior != null) {
            if (!prior.requestHash().equals(requestHash)) {
                throw conflict(ErrorCode.IDEMPOTENCY_CONFLICT, "Build key has different request");
            }
            return new Candidate(prior.buildId(), prior.jobId(), false);
        }
        if (repository.hasCandidate(projectId)) {
            throw conflict(ErrorCode.CONFLICTING_BUILD_RUNNING, "Another candidate is running");
        }
        if (!repository.releaseMatches(projectId, releaseId)) {
            throw conflict(
                    ErrorCode.DOMAIN_INACTIVE, "Ontology release is not published for Project");
        }
        var current = inputs.prepare(actorId, projectId, paperIds);
        if (!current.equals(frozenInputs)) {
            throw conflict(
                    ErrorCode.PAPER_NOT_READY, "Build input changed after manifest creation");
        }
        String expectedKey =
                "projects/" + projectId + "/builds/" + buildId + "/input-manifest.json";
        if (!expectedKey.equals(manifest.objectKey())
                || manifest.sha256() == null
                || !manifest.sha256().matches("[0-9a-f]{64}")
                || manifest.sizeBytes() <= 0) {
            throw conflict(ErrorCode.BUILD_NOT_READY, "Build manifest reference is invalid");
        }
        try {
            int number = repository.nextNumber(projectId);
            UUID messageId = UUID.randomUUID();
            UUID paperManifestId =
                    UUID.nameUUIDFromBytes(
                            ("paper-manifest:" + buildId).getBytes(StandardCharsets.UTF_8));
            String type = mode + "_GRAPH";
            var now = clock.instant();
            Map<String, Object> data = new TreeMap<>();
            data.put("projectId", projectId);
            data.put("jobId", jobId);
            data.put("buildId", buildId);
            data.put("paperManifestId", paperManifestId);
            data.put("ontologyReleaseId", releaseId);
            data.put("requestedByMemberId", memberId);
            data.put("manifestObjectKey", manifest.objectKey());
            data.put("manifestHash", manifest.sha256());
            if (reuseArtifactFromBuildId != null) {
                data.put("reuseArtifactFromBuildId", reuseArtifactFromBuildId);
            }
            Map<String, Object> envelope = new TreeMap<>();
            envelope.put("messageId", messageId);
            envelope.put("messageType", type);
            envelope.put("schemaVersion", 1);
            envelope.put("occurredAt", now.toString());
            envelope.put("producer", "core-platform-service");
            envelope.put("correlationId", correlationId);
            envelope.put("causationId", null);
            envelope.put("aggregateId", buildId);
            envelope.put("idempotencyKey", idempotencyKey);
            envelope.put("data", data);
            String papersJson = mapper.writeValueAsString(current);
            String payload = mapper.writeValueAsString(envelope);
            repository.insertJob(
                    jobId,
                    projectId,
                    memberId,
                    mode,
                    correlationId,
                    idempotencyKey,
                    requestHash,
                    now);
            repository.insertBuild(
                    buildId,
                    projectId,
                    jobId,
                    number,
                    mode,
                    papersJson,
                    manifest.objectKey(),
                    manifest.sha256(),
                    releaseId,
                    pipelineConfigId,
                    now);
            repository.appendOutbox(messageId, buildId, type, payload, now);
            repository.audit(projectId, actorId, memberId, buildId, correlationId, now);
            return new Candidate(buildId, jobId, true);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Build command serialization failed", ex);
        }
    }

    public record Candidate(UUID buildId, UUID jobId, boolean created) {}

    private String requestHash(
            UUID actorId,
            UUID projectId,
            List<UUID> paperIds,
            String mode,
            String configId,
            UUID reuseArtifactFromBuildId) {
        try {
            Map<String, Object> request = new TreeMap<>();
            request.put("actorId", actorId);
            request.put("projectId", projectId);
            request.put("paperIds", paperIds.stream().sorted().toList());
            request.put("mode", mode);
            request.put("pipelineConfigId", configId);
            if (reuseArtifactFromBuildId != null) {
                request.put("reuseArtifactFromBuildId", reuseArtifactFromBuildId);
            }
            byte[] bytes = mapper.writeValueAsBytes(request);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (JsonProcessingException | NoSuchAlgorithmException ex) {
            throw new IllegalStateException("Build request hashing failed", ex);
        }
    }

    private static ApiException conflict(ErrorCode code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message);
    }
}
