package com.scigraphrag.core.modules.graph.service.impl;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
public class ResearchFindingJpaRepository {
    private final EntityManager em;

    @Transactional
    public Finding save(
            UUID id,
            UUID projectId,
            UUID buildId,
            UUID memberId,
            UUID resultId,
            String type,
            String title,
            String snapshot,
            String snapshotHash,
            String selectionKey,
            String key,
            String requestHash,
            UUID correlationId,
            Instant now) {
        em.createNativeQuery(
                        "INSERT INTO research_findings (id, project_id, build_id, creator_member_id, "
                                + "result_snapshot_id, result_type, title, snapshot_json, snapshot_hash, "
                                + "selection_key, current_validity, idempotency_key, request_hash, created_at, "
                                + "validity_checked_at) VALUES (:id,:projectId,:buildId,:memberId,:resultId,"
                                + ":type,:title,cast(:snapshot AS jsonb),:snapshotHash,:selectionKey,'STILL_SUPPORTED',"
                                + ":key,:requestHash,:now,:now) ON CONFLICT DO NOTHING")
                .setParameter("id", id)
                .setParameter("projectId", projectId)
                .setParameter("buildId", buildId)
                .setParameter("memberId", memberId)
                .setParameter("resultId", resultId)
                .setParameter("type", type)
                .setParameter("title", title)
                .setParameter("snapshot", snapshot)
                .setParameter("snapshotHash", snapshotHash)
                .setParameter("selectionKey", selectionKey)
                .setParameter("key", key)
                .setParameter("requestHash", requestHash)
                .setParameter("now", now)
                .executeUpdate();
        Finding finding = byKey(projectId, key);
        if (finding == null) finding = byResult(projectId, resultId, selectionKey);
        if (finding == null) throw new IllegalStateException("Research finding was not persisted");
        if (finding.id().equals(id)) {
            em.createNativeQuery(
                            "INSERT INTO audit_events (id, actor_user_id, actor_member_id, project_id, "
                                    + "action, target_type, target_id, correlation_id, created_at) VALUES "
                                    + "(:auditId,NULL,:memberId,:projectId,'RESEARCH_FINDING_SAVED',"
                                    + "'RESEARCH_FINDING',:findingId,:correlationId,:now)")
                    .setParameter("auditId", UUID.randomUUID())
                    .setParameter("memberId", memberId)
                    .setParameter("projectId", projectId)
                    .setParameter("findingId", id)
                    .setParameter("correlationId", correlationId)
                    .setParameter("now", now)
                    .executeUpdate();
        }
        return finding;
    }

    @Transactional(readOnly = true)
    public Finding get(UUID projectId, UUID findingId) {
        List<?> rows =
                em.createNativeQuery(FIELDS + "WHERE rf.project_id=:projectId AND rf.id=:id")
                        .setParameter("projectId", projectId)
                        .setParameter("id", findingId)
                        .getResultList();
        return rows.isEmpty() ? null : map((Object[]) rows.getFirst());
    }

    @Transactional(readOnly = true)
    public List<Finding> list(UUID projectId, int page, int size) {
        return em
                .createNativeQuery(
                        FIELDS
                                + "WHERE rf.project_id=:projectId ORDER BY rf.created_at DESC, rf.id DESC")
                .setParameter("projectId", projectId)
                .setFirstResult(Math.multiplyExact(page, size))
                .setMaxResults(size)
                .getResultList()
                .stream()
                .map(value -> map((Object[]) value))
                .toList();
    }

    @Transactional(readOnly = true)
    public long count(UUID projectId) {
        return ((Number)
                        em.createNativeQuery(
                                        "SELECT count(*) FROM research_findings WHERE project_id=:projectId")
                                .setParameter("projectId", projectId)
                                .getSingleResult())
                .longValue();
    }

    @Transactional
    public void updateValidity(
            UUID projectId, UUID id, String validity, Instant checkedAt, String checkError) {
        em.createNativeQuery(
                        "UPDATE research_findings SET current_validity=:validity, "
                                + "validity_checked_at=:checkedAt, check_error=:checkError "
                                + "WHERE project_id=:projectId AND id=:id")
                .setParameter("validity", validity)
                .setParameter("checkedAt", checkedAt)
                .setParameter("checkError", checkError)
                .setParameter("projectId", projectId)
                .setParameter("id", id)
                .executeUpdate();
    }

    private Finding byKey(UUID projectId, String key) {
        List<?> rows =
                em.createNativeQuery(
                                FIELDS
                                        + "WHERE rf.project_id=:projectId AND rf.idempotency_key=:key")
                        .setParameter("projectId", projectId)
                        .setParameter("key", key)
                        .getResultList();
        return rows.isEmpty() ? null : map((Object[]) rows.getFirst());
    }

    private Finding byResult(UUID projectId, UUID resultId, String selectionKey) {
        List<?> rows =
                em.createNativeQuery(
                                FIELDS
                                        + "WHERE rf.project_id=:projectId AND rf.result_snapshot_id=:resultId "
                                        + "AND rf.selection_key=:selectionKey")
                        .setParameter("projectId", projectId)
                        .setParameter("resultId", resultId)
                        .setParameter("selectionKey", selectionKey)
                        .getResultList();
        return rows.isEmpty() ? null : map((Object[]) rows.getFirst());
    }

    private static Finding map(Object[] row) {
        return new Finding(
                (UUID) row[0],
                (UUID) row[1],
                (UUID) row[2],
                (UUID) row[3],
                (UUID) row[4],
                (String) row[5],
                (String) row[6],
                row[7].toString(),
                (String) row[8],
                (String) row[9],
                (String) row[10],
                toInstant(row[11]),
                row[12] == null ? null : toInstant(row[12]),
                (String) row[13],
                (String) row[14],
                (String) row[15]);
    }

    private static Instant toInstant(Object value) {
        return value instanceof Instant instant ? instant : ((OffsetDateTime) value).toInstant();
    }

    private static final String FIELDS =
            "SELECT rf.id, rf.project_id, rf.build_id, rf.creator_member_id, "
                    + "rf.result_snapshot_id, rf.result_type, rf.title, rf.snapshot_json, "
                    + "rf.snapshot_hash, rf.current_validity, rf.request_hash, rf.created_at, "
                    + "rf.validity_checked_at, rf.check_error, u.display_name, u.normalized_email "
                    + "FROM research_findings rf JOIN project_members pm "
                    + "ON pm.project_id=rf.project_id AND pm.id=rf.creator_member_id "
                    + "JOIN users u ON u.id=pm.user_id ";

    public record Finding(
            UUID id,
            UUID projectId,
            UUID buildId,
            UUID creatorMemberId,
            UUID resultId,
            String resultType,
            String title,
            String snapshot,
            String snapshotHash,
            String currentValidity,
            String requestHash,
            Instant createdAt,
            Instant validityCheckedAt,
            String checkError,
            String creatorDisplayName,
            String creatorEmail) {}
}
