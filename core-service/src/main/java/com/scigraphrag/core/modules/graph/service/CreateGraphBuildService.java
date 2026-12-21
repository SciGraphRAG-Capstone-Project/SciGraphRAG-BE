package com.scigraphrag.core.modules.graph.service;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.config.graph.GraphPipelineProperties;
import com.scigraphrag.core.modules.graph.dto.request.CreateGraphBuildRequest;
import com.scigraphrag.core.modules.graph.service.impl.GraphBuildCandidateJpaRepository;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class CreateGraphBuildService {
    private final GraphBuildInputService inputs;
    private final GraphBuildManifestService manifests;
    private final GraphBuildCandidateService candidates;
    private final GraphBuildCandidateJpaRepository repository;
    private final GraphBuildQueryService queries;
    private final GraphPipelineProperties pipeline;

    public Accepted create(
            UUID actorId, UUID projectId, String idempotencyKey, CreateGraphBuildRequest request) {
        if (request == null
                || request.paperIds() == null
                || request.paperIds().stream().distinct().count() != request.paperIds().size()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    ErrorCode.VALIDATION_ERROR,
                    "Distinct Paper IDs required");
        }
        if (request.reuseArtifactFromBuildId() != null && !"REBUILD".equals(request.buildMode())) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    ErrorCode.VALIDATION_ERROR,
                    "Artifact reuse requires REBUILD mode");
        }
        String configId;
        java.util.Map<String, String> pins;
        try {
            configId = pipeline.resolveConfigId(request.pipelineConfigId());
            pins = pipeline.pins();
        } catch (IllegalStateException missingPin) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.BUILD_NOT_READY,
                    "Approved graph pipeline configuration is not available");
        }
        var project = inputs.authorize(actorId, projectId);
        UUID releaseId = repository.publishedRelease(projectId);
        if (releaseId == null) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.DOMAIN_INACTIVE,
                    "Project has no published ontology release");
        }
        var ontology = repository.ontologySnapshot(projectId, releaseId);
        if (ontology == null) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.BUILD_NOT_READY,
                    "Published domain ontology could not be resolved");
        }
        var selected = inputs.prepare(actorId, projectId, request.paperIds());
        UUID reuseArtifactFromBuildId = request.reuseArtifactFromBuildId();
        if (reuseArtifactFromBuildId != null) {
            var source = queries.get(actorId, projectId, reuseArtifactFromBuildId);
            if (!"FAILED".equals(source.status())
                    || !java.util.Set.copyOf(source.paperIds())
                            .equals(java.util.Set.copyOf(request.paperIds()))) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        ErrorCode.BUILD_NOT_READY,
                        "Source build is not a failed build with the selected Papers");
            }
        }
        UUID buildId = UUID.randomUUID();
        UUID jobId = UUID.randomUUID();
        UUID correlationId = UUID.randomUUID();
        var manifest =
                manifests.write(
                        projectId,
                        buildId,
                        project.currentMembership().id(),
                        releaseId,
                        ontology,
                        configId,
                        pins,
                        selected);
        try {
            var candidate =
                    candidates.commit(
                            actorId,
                            projectId,
                            idempotencyKey,
                            request.paperIds(),
                            request.buildMode(),
                            configId,
                            releaseId,
                            buildId,
                            jobId,
                            correlationId,
                            selected,
                            manifest,
                            reuseArtifactFromBuildId);
            if (!candidate.created()) manifests.delete(manifest);
            var build = queries.get(actorId, projectId, candidate.buildId());
            var job = repository.job(projectId, candidate.jobId(), candidate.buildId());
            return new Accepted(build, job);
        } catch (RuntimeException failure) {
            manifests.delete(manifest);
            throw failure;
        }
    }

    public record Accepted(GraphBuildQueryService.Build graphBuild, Job job) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Job(
            UUID id,
            UUID projectId,
            UUID requestedByMemberId,
            String jobType,
            String targetType,
            String targetId,
            UUID correlationId,
            String status,
            String failureCode,
            Instant requestedAt,
            Instant startedAt,
            Instant completedAt) {}
}
