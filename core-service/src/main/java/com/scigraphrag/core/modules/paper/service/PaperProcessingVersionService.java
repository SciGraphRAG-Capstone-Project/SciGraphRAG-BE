package com.scigraphrag.core.modules.paper.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import com.scigraphrag.core.modules.project.enums.ProjectStatus;
import com.scigraphrag.core.modules.project.service.ProjectService;
import jakarta.persistence.EntityManager;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class PaperProcessingVersionService {
    private static final String FIELDS =
            "SELECT id,project_id,paper_id,source_id,version_number,job_id,configuration_id,"
                    + "input_sha256,status,previous_processing_run_id,parse_artifact_sha256,"
                    + "chunk_artifact_sha256,language,machine_readable,issue_codes,created_at,completed_at "
                    + "FROM paper_processing_runs ";

    private final EntityManager em;
    private final ObjectMapper mapper;
    private final IdentityDirectoryService identities;
    private final ProjectService projects;
    private final PaperProcessingCommandService commands;
    private final AuditService audit;

    @Transactional(readOnly = true)
    public List<Version> list(UUID actorId, UUID projectId, UUID paperId) {
        authorize(actorId, projectId, false);
        requireLinkedPaper(projectId, paperId, false);
        return ((List<?>)
                        em.createNativeQuery(
                                        FIELDS
                                                + "WHERE project_id=:projectId AND paper_id=:paperId "
                                                + "ORDER BY version_number DESC")
                                .setParameter("projectId", projectId)
                                .setParameter("paperId", paperId)
                                .getResultList())
                .stream().map(row -> map((Object[]) row)).toList();
    }

    @Transactional(readOnly = true)
    public Version get(UUID actorId, UUID projectId, UUID paperId, UUID versionId) {
        authorize(actorId, projectId, false);
        requireLinkedPaper(projectId, paperId, false);
        return require(projectId, paperId, versionId);
    }

    @Transactional
    public Version reprocess(
            UUID actorId, UUID projectId, UUID paperId, UUID correlationId, String idempotencyKey) {
        var member = authorize(actorId, projectId, true);
        em.createNativeQuery("SELECT id FROM projects WHERE id=:projectId FOR UPDATE")
                .setParameter("projectId", projectId)
                .getSingleResult();
        List<?> replay =
                em.createNativeQuery(
                                "SELECT id,paper_id FROM paper_processing_runs WHERE project_id=:projectId "
                                        + "AND request_idempotency_key=:key")
                        .setParameter("projectId", projectId)
                        .setParameter("key", idempotencyKey)
                        .getResultList();
        if (!replay.isEmpty()) {
            Object[] prior = (Object[]) replay.getFirst();
            if (!paperId.equals(prior[1])) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        ErrorCode.IDEMPOTENCY_CONFLICT,
                        "Idempotency key was used for another Paper processing request");
            }
            return require(projectId, paperId, (UUID) prior[0]);
        }
        Object[] source = requireLinkedPaper(projectId, paperId, true);
        UUID sourceId = (UUID) source[0];
        UUID previousRunId = latestRunId(projectId, paperId);
        UUID runId =
                commands.schedule(
                        projectId,
                        paperId,
                        sourceId,
                        (String) source[1],
                        ((String) source[2]).trim(),
                        ((Number) source[3]).longValue(),
                        correlationId,
                        previousRunId,
                        idempotencyKey);
        em.createNativeQuery(
                        "UPDATE project_papers SET status='PROCESSING' WHERE project_id=:projectId "
                                + "AND paper_id=:paperId AND source_id=:sourceId AND linked=true")
                .setParameter("projectId", projectId)
                .setParameter("paperId", paperId)
                .setParameter("sourceId", sourceId)
                .executeUpdate();
        audit.record(
                actorId,
                member.id(),
                projectId,
                "PAPER_REPROCESS_REQUESTED",
                "PAPER_PROCESSING_RUN",
                runId,
                null);
        return require(projectId, paperId, runId);
    }

    private ProjectService.MembershipView authorize(
            UUID actorId, UUID projectId, boolean mutation) {
        if (!identities.isActive(actorId)) throw denied("Active account required");
        var project = projects.getProject(actorId, projectId);
        var member = project.currentMembership();
        boolean readable =
                project.status() == ProjectStatus.ACTIVE
                        || (!mutation && project.status() == ProjectStatus.ARCHIVED);
        if (!readable
                || member == null
                || !member.effectivePermissions().contains("PROJECT_VIEW")
                || (mutation && !member.effectivePermissions().contains("PAPER_REPROCESS"))) {
            throw denied("Paper processing version access denied");
        }
        return member;
    }

    private Object[] requireLinkedPaper(UUID projectId, UUID paperId, boolean lock) {
        List<?> rows =
                em.createNativeQuery(
                                "SELECT source.id,source.final_object_key,source.sha256,source.size_bytes "
                                        + "FROM project_papers occurrence JOIN paper_sources source "
                                        + "ON source.project_id=occurrence.project_id AND source.paper_id=occurrence.paper_id "
                                        + "AND source.id=occurrence.source_id WHERE occurrence.project_id=:projectId "
                                        + "AND occurrence.paper_id=:paperId AND occurrence.linked=true"
                                        + (lock ? " FOR UPDATE OF occurrence" : ""))
                        .setParameter("projectId", projectId)
                        .setParameter("paperId", paperId)
                        .getResultList();
        if (rows.size() != 1) {
            throw new ApiException(
                    HttpStatus.NOT_FOUND,
                    ErrorCode.RESOURCE_NOT_FOUND,
                    "Paper was not found in Project Library");
        }
        return (Object[]) rows.getFirst();
    }

    private UUID latestRunId(UUID projectId, UUID paperId) {
        List<?> rows =
                em.createNativeQuery(
                                "SELECT id FROM paper_processing_runs WHERE project_id=:projectId "
                                        + "AND paper_id=:paperId ORDER BY version_number DESC LIMIT 1")
                        .setParameter("projectId", projectId)
                        .setParameter("paperId", paperId)
                        .getResultList();
        return rows.isEmpty() ? null : (UUID) rows.getFirst();
    }

    private Version require(UUID projectId, UUID paperId, UUID versionId) {
        List<?> rows =
                em.createNativeQuery(
                                FIELDS
                                        + "WHERE project_id=:projectId AND paper_id=:paperId AND id=:versionId")
                        .setParameter("projectId", projectId)
                        .setParameter("paperId", paperId)
                        .setParameter("versionId", versionId)
                        .getResultList();
        if (rows.isEmpty()) {
            throw new ApiException(
                    HttpStatus.NOT_FOUND,
                    ErrorCode.RESOURCE_NOT_FOUND,
                    "Paper processing version was not found");
        }
        return map((Object[]) rows.getFirst());
    }

    private Version map(Object[] row) {
        try {
            Instant createdAt = instant(row[15]);
            Instant completedAt = row[16] == null ? null : instant(row[16]);
            return new Version(
                    (UUID) row[0],
                    (UUID) row[1],
                    (UUID) row[2],
                    (UUID) row[3],
                    ((Number) row[4]).intValue(),
                    (UUID) row[5],
                    (String) row[6],
                    ((String) row[7]).trim(),
                    (String) row[8],
                    (UUID) row[9],
                    new Artifact(
                            row[10] != null, row[10] == null ? null : ((String) row[10]).trim()),
                    new Artifact(
                            row[11] != null, row[11] == null ? null : ((String) row[11]).trim()),
                    (String) row[12],
                    (Boolean) row[13],
                    mapper.readValue(String.valueOf(row[14]), new TypeReference<List<String>>() {}),
                    createdAt,
                    completedAt,
                    completedAt == null
                            ? null
                            : Duration.between(createdAt, completedAt).toSeconds());
        } catch (Exception failure) {
            throw new ApiException(
                    HttpStatus.INTERNAL_SERVER_ERROR,
                    ErrorCode.INTERNAL_ERROR,
                    "Paper processing version metadata is invalid");
        }
    }

    private static Instant instant(Object value) {
        return value instanceof Instant instant ? instant : ((OffsetDateTime) value).toInstant();
    }

    private static ApiException denied(String message) {
        return new ApiException(HttpStatus.FORBIDDEN, ErrorCode.PERMISSION_DENIED, message);
    }

    public record Artifact(boolean available, String sha256) {}

    public record Version(
            UUID id,
            UUID projectId,
            UUID paperId,
            UUID sourceId,
            int versionNumber,
            UUID jobId,
            String configurationId,
            String inputSha256,
            String status,
            UUID previousProcessingVersionId,
            Artifact parseArtifact,
            Artifact chunkArtifact,
            String language,
            Boolean machineReadable,
            List<String> issueCodes,
            Instant createdAt,
            Instant completedAt,
            Long durationSeconds) {}
}
