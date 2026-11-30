package com.scigraphrag.core.modules.graph.service;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.audit.service.AuditService;
import jakarta.persistence.EntityManager;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class GraphBuildActivationService {
    private final EntityManager em;
    private final GraphBuildInputService access;
    private final GraphBuildQueryService queries;
    private final AuditService audit;

    @Transactional
    public GraphBuildQueryService.Build activate(UUID actorId, UUID projectId, UUID buildId) {
        var project = access.authorize(actorId, projectId);
        em.createNativeQuery("SELECT id FROM projects WHERE id=:projectId FOR UPDATE")
                .setParameter("projectId", projectId)
                .getSingleResult();
        var rows =
                em.createNativeQuery(
                                "SELECT status,active,completed_at FROM graph_builds "
                                        + "WHERE project_id=:projectId AND id=:buildId FOR UPDATE")
                        .setParameter("projectId", projectId)
                        .setParameter("buildId", buildId)
                        .getResultList();
        if (rows.isEmpty()) {
            throw new ApiException(
                    HttpStatus.NOT_FOUND,
                    ErrorCode.RESOURCE_NOT_FOUND,
                    "Graph build was not found");
        }
        Object[] target = (Object[]) rows.getFirst();
        if ((Boolean) target[1]) return queries.get(actorId, projectId, buildId);
        if (!"ACTIVE".equals(target[0]) || target[2] == null) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.BUILD_NOT_READY,
                    "Only a completed successful graph build can become active");
        }
        em.createNativeQuery(
                        "UPDATE graph_builds SET active=false WHERE project_id=:projectId AND active=true")
                .setParameter("projectId", projectId)
                .executeUpdate();
        int changed =
                em.createNativeQuery(
                                "UPDATE graph_builds SET active=true,activated_at=now() "
                                        + "WHERE project_id=:projectId AND id=:buildId AND status='ACTIVE' AND active=false")
                        .setParameter("projectId", projectId)
                        .setParameter("buildId", buildId)
                        .executeUpdate();
        if (changed != 1) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.BUILD_VERSION_CONFLICT,
                    "Graph activation conflicted with another request");
        }
        audit.record(
                actorId,
                project.currentMembership().id(),
                projectId,
                "GRAPH_BUILD_MANUALLY_ACTIVATED",
                "GRAPH_BUILD",
                buildId,
                null);
        return queries.get(actorId, projectId, buildId);
    }
}
