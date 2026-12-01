package com.scigraphrag.core.modules.graph.service;

import jakarta.persistence.EntityManager;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class GraphProcessingInputRepository {
    private final EntityManager em;

    public ProcessingInput latest(UUID projectId, UUID paperId, UUID sourceId, String sourceHash) {
        var rows =
                em.createNativeQuery(
                                "SELECT id, configuration_id, parse_artifact_key, parse_artifact_sha256, "
                                        + "chunk_artifact_key, chunk_artifact_sha256 FROM paper_processing_runs "
                                        + "WHERE project_id = :projectId AND paper_id = :paperId "
                                        + "AND source_id = :sourceId AND input_sha256 = :sourceHash "
                                        + "AND status IN ('READY', 'PARTIAL') "
                                        + "ORDER BY completed_at DESC, id DESC LIMIT 1")
                        .setParameter("projectId", projectId)
                        .setParameter("paperId", paperId)
                        .setParameter("sourceId", sourceId)
                        .setParameter("sourceHash", sourceHash)
                        .getResultList();
        if (rows.isEmpty()) return null;
        Object[] row = (Object[]) rows.getFirst();
        return new ProcessingInput(
                (UUID) row[0],
                (String) row[1],
                (String) row[2],
                (String) row[3],
                (String) row[4],
                (String) row[5]);
    }

    public ProcessingInput latestLinked(UUID projectId, UUID paperId) {
        var rows =
                em.createNativeQuery(
                                "SELECT r.id, r.configuration_id, r.parse_artifact_key, "
                                        + "r.parse_artifact_sha256, r.chunk_artifact_key, "
                                        + "r.chunk_artifact_sha256 FROM paper_processing_runs r "
                                        + "JOIN project_papers p ON p.project_id=r.project_id "
                                        + "AND p.paper_id=r.paper_id AND p.source_id=r.source_id "
                                        + "JOIN paper_sources s ON s.project_id=p.project_id "
                                        + "AND s.paper_id=p.paper_id AND s.id=p.source_id "
                                        + "WHERE p.project_id=:projectId AND p.paper_id=:paperId "
                                        + "AND p.linked=true AND r.input_sha256=s.sha256 "
                                        + "AND r.status IN ('READY','PARTIAL') "
                                        + "ORDER BY r.completed_at DESC,r.id DESC LIMIT 1")
                        .setParameter("projectId", projectId)
                        .setParameter("paperId", paperId)
                        .getResultList();
        if (rows.isEmpty()) return null;
        Object[] row = (Object[]) rows.getFirst();
        return new ProcessingInput(
                (UUID) row[0],
                (String) row[1],
                (String) row[2],
                (String) row[3],
                (String) row[4],
                (String) row[5]);
    }

    public record ProcessingInput(
            UUID runId,
            String configId,
            String parseObjectKey,
            String parseSha256,
            String chunkObjectKey,
            String chunkSha256) {}
}
