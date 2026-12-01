package com.scigraphrag.core.modules.graph.service;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import jakarta.persistence.EntityManager;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Applies a verified worker outcome inside the Core business transaction. */
@Service
@RequiredArgsConstructor
public class GraphActivationService {
    private final EntityManager em;

    // Called from afterCommit: the original transaction's resources can still be bound
    // to this thread. A new transaction is required for the activation to commit.
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean applyResult(
            UUID projectId, UUID buildId, UUID jobId, String manifestHash, GateResult gates) {
        // Serialize candidate/active transitions for this Project.
        em.createNativeQuery("SELECT id FROM projects WHERE id = :projectId FOR UPDATE")
                .setParameter("projectId", projectId)
                .getSingleResult();
        var rows =
                em.createNativeQuery(
                                "SELECT status, manifest_hash, ai_job_id FROM graph_builds "
                                        + "WHERE id = :buildId AND project_id = :projectId FOR UPDATE")
                        .setParameter("buildId", buildId)
                        .setParameter("projectId", projectId)
                        .getResultList();
        if (rows.size() != 1) {
            throw conflict(ErrorCode.BUILD_VERSION_CONFLICT, "Build does not belong to Project");
        }
        Object[] row = (Object[]) rows.getFirst();
        if (!jobId.equals(row[2]) || !manifestHash.equals(row[1])) {
            throw conflict(ErrorCode.BUILD_VERSION_CONFLICT, "Build result lineage mismatch");
        }
        if ("ACTIVE".equals(row[0])) {
            return true;
        }
        if (!"VALIDATING".equals(row[0])) {
            throw conflict(ErrorCode.BUILD_NOT_READY, "Candidate is not validating");
        }
        if (gates == null || !gates.allPassed()) {
            em.createNativeQuery(
                            "UPDATE graph_builds SET status = 'FAILED', completed_at = now() "
                                    + "WHERE id = :buildId AND project_id = :projectId")
                    .setParameter("buildId", buildId)
                    .setParameter("projectId", projectId)
                    .executeUpdate();
            em.createNativeQuery(
                            "INSERT INTO graph_build_status_history "
                                    + "(id,project_id,graph_build_id,status,entered_at) "
                                    + "VALUES (:id,:projectId,:buildId,'FAILED',now())")
                    .setParameter("id", UUID.randomUUID())
                    .setParameter("projectId", projectId)
                    .setParameter("buildId", buildId)
                    .executeUpdate();
            em.createNativeQuery(
                            "UPDATE ai_jobs SET status = 'FAILED', updated_at = now(), completed_at = now() "
                                    + "WHERE id = :jobId AND project_id = :projectId")
                    .setParameter("jobId", jobId)
                    .setParameter("projectId", projectId)
                    .executeUpdate();
            return false;
        }
        em.createNativeQuery(
                        "UPDATE graph_builds SET active = false WHERE project_id = :projectId AND active")
                .setParameter("projectId", projectId)
                .executeUpdate();
        int updated =
                em.createNativeQuery(
                                "UPDATE graph_builds SET active = true, status = 'ACTIVE', "
                                        + "activated_at = now(), completed_at = now() "
                                        + "WHERE id = :buildId AND project_id = :projectId AND status = 'VALIDATING'")
                        .setParameter("buildId", buildId)
                        .setParameter("projectId", projectId)
                        .executeUpdate();
        if (updated != 1) {
            throw conflict(ErrorCode.BUILD_VERSION_CONFLICT, "Graph activation conflicted");
        }
        em.createNativeQuery(
                        "INSERT INTO graph_build_status_history "
                                + "(id,project_id,graph_build_id,status,entered_at) "
                                + "VALUES (:id,:projectId,:buildId,'ACTIVE',now())")
                .setParameter("id", UUID.randomUUID())
                .setParameter("projectId", projectId)
                .setParameter("buildId", buildId)
                .executeUpdate();
        em.createNativeQuery(
                        "UPDATE ai_jobs SET status = 'SUCCEEDED', updated_at = now(), completed_at = now() "
                                + "WHERE id = :jobId AND project_id = :projectId")
                .setParameter("jobId", jobId)
                .setParameter("projectId", projectId)
                .executeUpdate();
        return true;
    }

    public record GateResult(
            boolean artifactGatePassed,
            boolean scientificGatePassed,
            boolean integrityGatePassed,
            boolean retrievalReadinessGatePassed) {
        public boolean allPassed() {
            return artifactGatePassed
                    && scientificGatePassed
                    && integrityGatePassed
                    && retrievalReadinessGatePassed;
        }
    }

    private static ApiException conflict(ErrorCode code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message);
    }
}
