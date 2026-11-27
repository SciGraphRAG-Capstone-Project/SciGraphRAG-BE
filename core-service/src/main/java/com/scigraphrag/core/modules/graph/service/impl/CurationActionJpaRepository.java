package com.scigraphrag.core.modules.graph.service.impl;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
public class CurationActionJpaRepository {
    private final EntityManager em;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Reservation reserve(
            UUID actionId,
            UUID projectId,
            UUID buildId,
            UUID memberId,
            String actionType,
            UUID targetId,
            UUID mergeTargetId,
            String reason,
            String key,
            String requestHash,
            UUID correlationId,
            Instant now) {
        int inserted =
                em.createNativeQuery(
                                "INSERT INTO curation_actions (id, project_id, build_id, actor_member_id, "
                                        + "action_type, target_id, merge_target_entity_id, reason, "
                                        + "idempotency_key, request_hash, application_status, correlation_id, "
                                        + "created_at) VALUES (:id,:projectId,:buildId,:memberId,:type,:targetId,"
                                        + ":mergeTargetId,:reason,:key,:hash,'VALIDATING',:correlationId,:now) "
                                        + "ON CONFLICT (project_id, idempotency_key) DO NOTHING")
                        .setParameter("id", actionId)
                        .setParameter("projectId", projectId)
                        .setParameter("buildId", buildId)
                        .setParameter("memberId", memberId)
                        .setParameter("type", actionType)
                        .setParameter("targetId", targetId)
                        .setParameter("mergeTargetId", mergeTargetId)
                        .setParameter("reason", reason)
                        .setParameter("key", key)
                        .setParameter("hash", requestHash)
                        .setParameter("correlationId", correlationId)
                        .setParameter("now", now)
                        .executeUpdate();
        Action action = require(projectId, key, true);
        if (inserted == 1) return new Reservation(action, true);
        if (action.requestHash().equals(requestHash)
                && ("FAILED_VALIDATION".equals(action.status())
                        || "FAILED_APPLICATION".equals(action.status()))) {
            em.createNativeQuery(
                            "UPDATE curation_actions SET application_status='VALIDATING', applied_at=NULL "
                                    + "WHERE id=:id")
                    .setParameter("id", action.id())
                    .executeUpdate();
            return new Reservation(require(projectId, key, false), true);
        }
        return new Reservation(action, false);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void finish(UUID id, String status, Instant now) {
        em.createNativeQuery(
                        "UPDATE curation_actions SET application_status=:status, "
                                + "applied_at=CASE WHEN :status='APPLIED' "
                                + "THEN cast(:now AS timestamptz) ELSE NULL END "
                                + "WHERE id=:id AND application_status='VALIDATING'")
                .setParameter("status", status)
                .setParameter("now", now)
                .setParameter("id", id)
                .executeUpdate();
    }

    private Action require(UUID projectId, String key, boolean lock) {
        List<?> rows =
                em.createNativeQuery(
                                "SELECT id, request_hash, application_status FROM curation_actions "
                                        + "WHERE project_id=:projectId AND idempotency_key=:key"
                                        + (lock ? " FOR UPDATE" : ""))
                        .setParameter("projectId", projectId)
                        .setParameter("key", key)
                        .getResultList();
        if (rows.size() != 1) throw new IllegalStateException("Curation action was not reserved");
        Object[] row = (Object[]) rows.getFirst();
        return new Action((UUID) row[0], (String) row[1], (String) row[2]);
    }

    public record Action(UUID id, String requestHash, String status) {}

    public record Reservation(Action action, boolean executeProvider) {}
}
