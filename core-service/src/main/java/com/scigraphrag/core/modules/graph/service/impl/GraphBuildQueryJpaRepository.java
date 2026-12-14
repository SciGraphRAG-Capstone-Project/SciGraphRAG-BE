package com.scigraphrag.core.modules.graph.service.impl;

import com.scigraphrag.core.modules.paper.entity.PaperEntity;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class GraphBuildQueryJpaRepository {
    private static final String FIELDS =
            "SELECT id, project_id, ai_job_id, build_number, graph_schema_version, "
                    + "pipeline_config_id, status, quality_summary, active, activated_at, "
                    + "created_at, completed_at, paper_manifest_json FROM graph_builds ";
    private final EntityManager em;

    public long count(UUID projectId) {
        return ((Number)
                        em.createNativeQuery(
                                        "SELECT count(*) FROM graph_builds WHERE project_id = :projectId")
                                .setParameter("projectId", projectId)
                                .getSingleResult())
                .longValue();
    }

    public List<Object[]> list(UUID projectId, int page, int size) {
        return em.createNativeQuery(
                        FIELDS
                                + "WHERE project_id = :projectId "
                                + "ORDER BY created_at DESC, id DESC")
                .setParameter("projectId", projectId)
                .setFirstResult(Math.multiplyExact(page, size))
                .setMaxResults(size)
                .getResultList();
    }

    public Object[] find(UUID projectId, UUID buildId) {
        List<?> rows =
                em.createNativeQuery(FIELDS + "WHERE project_id = :projectId AND id = :buildId")
                        .setParameter("projectId", projectId)
                        .setParameter("buildId", buildId)
                        .getResultList();
        return rows.isEmpty() ? null : (Object[]) rows.getFirst();
    }

    public PaperEntity paper(UUID projectId, UUID paperId) {
        return em.createQuery(
                        "SELECT p FROM PaperEntity p WHERE p.projectId=:projectId AND p.id=:paperId",
                        PaperEntity.class)
                .setParameter("projectId", projectId)
                .setParameter("paperId", paperId)
                .getResultStream()
                .findFirst()
                .orElse(null);
    }

    public List<Object[]> stageHistory(UUID projectId, UUID buildId) {
        return em.createNativeQuery(
                        "SELECT status,entered_at FROM graph_build_status_history "
                                + "WHERE project_id=:projectId AND graph_build_id=:buildId ORDER BY entered_at,id")
                .setParameter("projectId", projectId)
                .setParameter("buildId", buildId)
                .getResultList();
    }

    public Object[] active(UUID projectId) {
        List<?> rows =
                em.createNativeQuery(
                                FIELDS
                                        + "WHERE project_id = :projectId "
                                        + "AND active = true AND status = 'ACTIVE'")
                        .setParameter("projectId", projectId)
                        .getResultList();
        return rows.isEmpty() ? null : (Object[]) rows.getFirst();
    }

    public UUID activeBuildId(UUID projectId) {
        List<?> rows =
                em.createNativeQuery(
                                "SELECT id FROM graph_builds WHERE project_id = :projectId "
                                        + "AND active = true AND status = 'ACTIVE'")
                        .setParameter("projectId", projectId)
                        .getResultList();
        return rows.isEmpty() ? null : (UUID) rows.getFirst();
    }

    public BuildScope scope(UUID projectId, UUID buildId) {
        List<?> rows =
                em.createNativeQuery(
                                "SELECT id, build_number, status, active FROM graph_builds "
                                        + "WHERE project_id = :projectId AND id = :buildId")
                        .setParameter("projectId", projectId)
                        .setParameter("buildId", buildId)
                        .getResultList();
        if (rows.isEmpty()) return null;
        Object[] row = (Object[]) rows.getFirst();
        return new BuildScope(
                (UUID) row[0], ((Number) row[1]).intValue(), (String) row[2], (Boolean) row[3]);
    }

    public record BuildScope(UUID id, int buildNumber, String status, boolean active) {}
}
