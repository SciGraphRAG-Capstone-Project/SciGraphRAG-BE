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

    public record ProcessingInput(
            UUID runId,
            String configId,
            String parseObjectKey,
            String parseSha256,
            String chunkObjectKey,
            String chunkSha256) {}
}
