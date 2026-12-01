package com.scigraphrag.core.modules.graph.service.impl;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.OffsetDateTime;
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
                                        + "requester_role, idempotency_key, request_hash, application_status, correlation_id, "
                                        + "created_at) VALUES (:id,:projectId,:buildId,:memberId,:type,:targetId,"
                                        + ":mergeTargetId,:reason,'OWNER',:key,:hash,'VALIDATING',:correlationId,:now) "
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
    public Action reserveRequest(
            UUID actionId,
            UUID projectId,
            UUID buildId,
            UUID memberId,
            String actionType,
            UUID targetId,
            UUID mergeTargetId,
            String reason,
            String detailJson,
            String requesterRole,
            String approvalStatus,
            String key,
            String requestHash,
            UUID correlationId,
            Instant now) {
        em.createNativeQuery(
                        "INSERT INTO curation_actions (id, project_id, build_id, actor_member_id, "
                                + "action_type, target_id, merge_target_entity_id, reason, detail_json, "
                                + "requester_role, idempotency_key, request_hash, application_status, approval_status, "
                                + "correlation_id, created_at) VALUES (:id,:projectId,:buildId,:memberId,"
                                + ":type,:targetId,:mergeTargetId,:reason,cast(:details AS jsonb),:requesterRole,"
                                + ":key,:hash,'RECORDED',:approvalStatus,:correlationId,:now) "
                                + "ON CONFLICT (project_id, idempotency_key) DO NOTHING")
                .setParameter("id", actionId)
                .setParameter("projectId", projectId)
                .setParameter("buildId", buildId)
                .setParameter("memberId", memberId)
                .setParameter("type", actionType)
                .setParameter("targetId", targetId)
                .setParameter("mergeTargetId", mergeTargetId)
                .setParameter("reason", reason)
                .setParameter("details", detailJson)
                .setParameter("requesterRole", requesterRole)
                .setParameter("approvalStatus", approvalStatus)
                .setParameter("key", key)
                .setParameter("hash", requestHash)
                .setParameter("correlationId", correlationId)
                .setParameter("now", now)
                .executeUpdate();
        return require(projectId, key, false);
    }

    @Transactional(readOnly = true)
    public RequestPage list(UUID projectId, String approvalStatus, int page, int size) {
        String filter = approvalStatus == null ? "" : " AND ca.approval_status=:status";
        var query =
                em.createNativeQuery(
                                requestSelect()
                                        + " WHERE ca.project_id=:projectId AND "
                                        + requestPredicate()
                                        + filter
                                        + " ORDER BY ca.created_at DESC LIMIT :size OFFSET :offset")
                        .setParameter("projectId", projectId)
                        .setParameter("size", size)
                        .setParameter("offset", page * size);
        var count =
                em.createNativeQuery(
                                "SELECT count(*) FROM curation_actions ca WHERE ca.project_id=:projectId AND "
                                        + requestPredicate()
                                        + filter)
                        .setParameter("projectId", projectId);
        if (approvalStatus != null) {
            query.setParameter("status", approvalStatus);
            count.setParameter("status", approvalStatus);
        }
        List<RequestRecord> items =
                ((List<?>) query.getResultList()).stream().map(row -> map((Object[]) row)).toList();
        return new RequestPage(items, ((Number) count.getSingleResult()).longValue());
    }

    @Transactional(readOnly = true)
    public RequestPage listForReviewer(
            UUID projectId, String reviewerRole, String approvalStatus, int page, int size) {
        String roleFilter =
                "OWNER".equals(reviewerRole)
                        ? " AND (ca.requester_role='CURATOR' OR "
                                + "(ca.curator_reviewed_by_member_id IS NOT NULL AND "
                                + "(ca.approval_status<>'REJECTED' OR ca.reviewed_by_member_id IS NOT NULL)))"
                        : " AND ca.requester_role='RESEARCHER'";
        String statusFilter = approvalStatus == null ? "" : " AND ca.approval_status=:status";
        String where =
                " WHERE ca.project_id=:projectId AND "
                        + requestPredicate()
                        + roleFilter
                        + statusFilter;
        var query =
                em.createNativeQuery(
                                requestSelect()
                                        + where
                                        + " ORDER BY ca.created_at DESC LIMIT :size OFFSET :offset")
                        .setParameter("projectId", projectId)
                        .setParameter("size", size)
                        .setParameter("offset", page * size);
        var count =
                em.createNativeQuery("SELECT count(*) FROM curation_actions ca" + where)
                        .setParameter("projectId", projectId);
        if (approvalStatus != null) {
            query.setParameter("status", approvalStatus);
            count.setParameter("status", approvalStatus);
        }
        List<RequestRecord> items =
                ((List<?>) query.getResultList()).stream().map(row -> map((Object[]) row)).toList();
        return new RequestPage(items, ((Number) count.getSingleResult()).longValue());
    }

    @Transactional(readOnly = true)
    public RequestPage listByRequester(
            UUID projectId, UUID requesterMemberId, String approvalStatus, int page, int size) {
        String filter = approvalStatus == null ? "" : " AND ca.approval_status=:status";
        String scope =
                " WHERE ca.project_id=:projectId AND ca.actor_member_id=:requesterMemberId AND ";
        var query =
                em.createNativeQuery(
                                requestSelect()
                                        + scope
                                        + requestPredicate()
                                        + filter
                                        + " ORDER BY ca.created_at DESC LIMIT :size OFFSET :offset")
                        .setParameter("projectId", projectId)
                        .setParameter("requesterMemberId", requesterMemberId)
                        .setParameter("size", size)
                        .setParameter("offset", page * size);
        var count =
                em.createNativeQuery(
                                "SELECT count(*) FROM curation_actions ca"
                                        + scope
                                        + requestPredicate()
                                        + filter)
                        .setParameter("projectId", projectId)
                        .setParameter("requesterMemberId", requesterMemberId);
        if (approvalStatus != null) {
            query.setParameter("status", approvalStatus);
            count.setParameter("status", approvalStatus);
        }
        List<RequestRecord> items =
                ((List<?>) query.getResultList()).stream().map(row -> map((Object[]) row)).toList();
        return new RequestPage(items, ((Number) count.getSingleResult()).longValue());
    }

    @Transactional(readOnly = true)
    public RequestRecord find(UUID projectId, UUID requestId) {
        List<?> rows =
                em.createNativeQuery(
                                requestSelect()
                                        + " WHERE ca.project_id=:projectId AND ca.id=:requestId AND "
                                        + requestPredicate())
                        .setParameter("projectId", projectId)
                        .setParameter("requestId", requestId)
                        .getResultList();
        return rows.isEmpty() ? null : map((Object[]) rows.getFirst());
    }

    @Transactional(readOnly = true)
    public RequestRecord findByRequester(UUID projectId, UUID requestId, UUID requesterMemberId) {
        List<?> rows =
                em.createNativeQuery(
                                requestSelect()
                                        + " WHERE ca.project_id=:projectId AND ca.id=:requestId"
                                        + " AND ca.actor_member_id=:requesterMemberId AND "
                                        + requestPredicate())
                        .setParameter("projectId", projectId)
                        .setParameter("requestId", requestId)
                        .setParameter("requesterMemberId", requesterMemberId)
                        .getResultList();
        return rows.isEmpty() ? null : map((Object[]) rows.getFirst());
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public DecisionReservation decide(
            UUID projectId,
            UUID requestId,
            UUID reviewerMemberId,
            String decision,
            String reviewReason,
            String key,
            String requestHash,
            Instant now) {
        List<?> rows =
                em.createNativeQuery(
                                "SELECT approval_status, decision_idempotency_key, decision_request_hash "
                                        + "FROM curation_actions ca WHERE project_id=:projectId AND id=:requestId AND "
                                        + requestPredicate()
                                        + " FOR UPDATE")
                        .setParameter("projectId", projectId)
                        .setParameter("requestId", requestId)
                        .getResultList();
        if (rows.isEmpty()) return new DecisionReservation(null, false, false);
        Object[] state = (Object[]) rows.getFirst();
        String current = (String) state[0];
        if (!"PENDING_OWNER".equals(current)) {
            boolean replay = key.equals(state[1]) && requestHash.equals(state[2]);
            return new DecisionReservation(findUnlocked(projectId, requestId), false, replay);
        }
        String approval = "APPROVE".equals(decision) ? "APPROVED" : "REJECTED";
        String application = "APPROVE".equals(decision) ? "VALIDATING" : "RECORDED";
        em.createNativeQuery(
                        "UPDATE curation_actions SET approval_status=:approval, "
                                + "application_status=:application, reviewed_by_member_id=:reviewer, "
                                + "reviewed_at=:now, review_reason=:reason, decision_idempotency_key=:key, "
                                + "decision_request_hash=:hash WHERE project_id=:projectId AND id=:requestId")
                .setParameter("approval", approval)
                .setParameter("application", application)
                .setParameter("reviewer", reviewerMemberId)
                .setParameter("now", now)
                .setParameter("reason", reviewReason)
                .setParameter("key", key)
                .setParameter("hash", requestHash)
                .setParameter("projectId", projectId)
                .setParameter("requestId", requestId)
                .executeUpdate();
        return new DecisionReservation(findUnlocked(projectId, requestId), true, false);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public DecisionReservation decideAsCurator(
            UUID projectId,
            UUID requestId,
            UUID reviewerMemberId,
            String decision,
            String reviewReason,
            String key,
            String requestHash,
            Instant now) {
        List<?> rows =
                em.createNativeQuery(
                                "SELECT approval_status, curator_decision_idempotency_key, "
                                        + "curator_decision_request_hash FROM curation_actions ca "
                                        + "WHERE project_id=:projectId AND id=:requestId "
                                        + "AND requester_role='RESEARCHER' AND "
                                        + requestPredicate()
                                        + " FOR UPDATE")
                        .setParameter("projectId", projectId)
                        .setParameter("requestId", requestId)
                        .getResultList();
        if (rows.isEmpty()) return new DecisionReservation(null, false, false);
        Object[] state = (Object[]) rows.getFirst();
        if (!"PENDING_CURATOR".equals(state[0])) {
            boolean replay = key.equals(state[1]) && requestHash.equals(state[2]);
            return new DecisionReservation(findUnlocked(projectId, requestId), false, replay);
        }
        String approval = "APPROVE".equals(decision) ? "PENDING_OWNER" : "REJECTED";
        em.createNativeQuery(
                        "UPDATE curation_actions SET approval_status=:approval, "
                                + "curator_reviewed_by_member_id=:reviewer, curator_reviewed_at=:now, "
                                + "curator_review_reason=:reason, curator_decision_idempotency_key=:key, "
                                + "curator_decision_request_hash=:hash WHERE project_id=:projectId "
                                + "AND id=:requestId")
                .setParameter("approval", approval)
                .setParameter("reviewer", reviewerMemberId)
                .setParameter("now", now)
                .setParameter("reason", reviewReason)
                .setParameter("key", key)
                .setParameter("hash", requestHash)
                .setParameter("projectId", projectId)
                .setParameter("requestId", requestId)
                .executeUpdate();
        return new DecisionReservation(findUnlocked(projectId, requestId), true, false);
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

    public record RequestPage(List<RequestRecord> items, long total) {}

    public record DecisionReservation(
            RequestRecord request, boolean executeProvider, boolean replay) {}

    public record RequestRecord(
            UUID id,
            UUID projectId,
            UUID buildId,
            UUID requesterMemberId,
            String requesterName,
            String requesterEmail,
            String requesterRole,
            String actionType,
            UUID targetId,
            UUID mergeTargetEntityId,
            String reason,
            String detailJson,
            String approvalStatus,
            String applicationStatus,
            Instant createdAt,
            UUID curatorReviewerMemberId,
            String curatorReviewerName,
            Instant curatorReviewedAt,
            String curatorReviewReason,
            UUID reviewerMemberId,
            String reviewerName,
            Instant reviewedAt,
            String reviewReason) {}

    private RequestRecord findUnlocked(UUID projectId, UUID requestId) {
        List<?> rows =
                em.createNativeQuery(
                                requestSelect()
                                        + " WHERE ca.project_id=:projectId AND ca.id=:requestId AND "
                                        + requestPredicate())
                        .setParameter("projectId", projectId)
                        .setParameter("requestId", requestId)
                        .getResultList();
        return rows.isEmpty() ? null : map((Object[]) rows.getFirst());
    }

    private static String requestSelect() {
        return "SELECT ca.id,ca.project_id,ca.build_id,ca.actor_member_id,u.display_name,"
                + "u.normalized_email,ca.requester_role,ca.action_type,ca.target_id,ca.merge_target_entity_id,ca.reason,"
                + "ca.detail_json,ca.approval_status,ca.application_status,ca.created_at,"
                + "ca.curator_reviewed_by_member_id,curator.display_name,ca.curator_reviewed_at,"
                + "ca.curator_review_reason,ca.reviewed_by_member_id,reviewer.display_name,"
                + "ca.reviewed_at,ca.review_reason "
                + "FROM curation_actions ca JOIN project_members pm ON pm.id=ca.actor_member_id "
                + "JOIN users u ON u.id=pm.user_id LEFT JOIN project_members cpm "
                + "ON cpm.id=ca.curator_reviewed_by_member_id LEFT JOIN users curator "
                + "ON curator.id=cpm.user_id LEFT JOIN project_members rpm "
                + "ON rpm.id=ca.reviewed_by_member_id LEFT JOIN users reviewer ON reviewer.id=rpm.user_id";
    }

    private static String requestPredicate() {
        return "(ca.approval_status <> 'APPROVED' OR ca.reviewed_by_member_id IS NOT NULL)";
    }

    private static RequestRecord map(Object[] row) {
        return new RequestRecord(
                (UUID) row[0],
                (UUID) row[1],
                (UUID) row[2],
                (UUID) row[3],
                (String) row[4],
                (String) row[5],
                (String) row[6],
                (String) row[7],
                (UUID) row[8],
                (UUID) row[9],
                (String) row[10],
                String.valueOf(row[11]),
                (String) row[12],
                (String) row[13],
                toInstant(row[14]),
                (UUID) row[15],
                (String) row[16],
                row[17] == null ? null : toInstant(row[17]),
                (String) row[18],
                (UUID) row[19],
                (String) row[20],
                row[21] == null ? null : toInstant(row[21]),
                (String) row[22]);
    }

    private static Instant toInstant(Object value) {
        return value instanceof Instant instant ? instant : ((OffsetDateTime) value).toInstant();
    }
}
