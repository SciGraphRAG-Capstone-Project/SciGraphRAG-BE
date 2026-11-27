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
public class ResearchResultJpaRepository {
    private final EntityManager em;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Reservation reserve(
            UUID resultId,
            UUID projectId,
            UUID buildId,
            UUID memberId,
            String type,
            String key,
            String requestHash,
            Instant now,
            Instant expiresAt) {
        int inserted =
                em.createNativeQuery(
                                "INSERT INTO research_result_snapshots (id, project_id, build_id, "
                                        + "requested_by_member_id, result_type, idempotency_key, request_hash, "
                                        + "status, created_at, expires_at) VALUES (:id, :projectId, :buildId, "
                                        + ":memberId, :type, :key, :hash, 'PENDING', :now, :expiresAt) "
                                        + "ON CONFLICT (project_id, result_type, idempotency_key) DO NOTHING")
                        .setParameter("id", resultId)
                        .setParameter("projectId", projectId)
                        .setParameter("buildId", buildId)
                        .setParameter("memberId", memberId)
                        .setParameter("type", type)
                        .setParameter("key", key)
                        .setParameter("hash", requestHash)
                        .setParameter("now", now)
                        .setParameter("expiresAt", expiresAt)
                        .executeUpdate();
        Snapshot snapshot = require(projectId, type, key, true);
        if (inserted == 1) return new Reservation(snapshot, true);
        if (snapshot.requestHash().equals(requestHash) && "FAILED".equals(snapshot.status())) {
            em.createNativeQuery(
                            "UPDATE research_result_snapshots SET status='PENDING', failure_code=NULL, "
                                    + "completed_at=NULL, expires_at=:expiresAt WHERE id=:id")
                    .setParameter("expiresAt", expiresAt)
                    .setParameter("id", snapshot.id())
                    .executeUpdate();
            return new Reservation(require(projectId, type, key, false), true);
        }
        return new Reservation(snapshot, false);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Snapshot complete(UUID id, String payload, String payloadHash, Instant completedAt) {
        int changed =
                em.createNativeQuery(
                                "UPDATE research_result_snapshots SET status='COMPLETED', "
                                        + "payload_json=cast(:payload AS jsonb), payload_hash=:hash, "
                                        + "completed_at=:completedAt WHERE id=:id AND status='PENDING'")
                        .setParameter("payload", payload)
                        .setParameter("hash", payloadHash)
                        .setParameter("completedAt", completedAt)
                        .setParameter("id", id)
                        .executeUpdate();
        if (changed != 1) throw new IllegalStateException("Research result reservation was lost");
        return byId(id, true);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void fail(UUID id, String failureCode, Instant completedAt) {
        em.createNativeQuery(
                        "UPDATE research_result_snapshots SET status='FAILED', failure_code=:code, "
                                + "completed_at=:completedAt WHERE id=:id AND status='PENDING'")
                .setParameter("code", failureCode)
                .setParameter("completedAt", completedAt)
                .setParameter("id", id)
                .executeUpdate();
    }

    @Transactional(readOnly = true)
    public Snapshot completed(UUID projectId, UUID resultId, String type) {
        List<?> rows =
                em.createNativeQuery(
                                FIELDS
                                        + "WHERE project_id=:projectId AND id=:id "
                                        + "AND result_type=:type AND status='COMPLETED'")
                        .setParameter("projectId", projectId)
                        .setParameter("id", resultId)
                        .setParameter("type", type)
                        .getResultList();
        return rows.isEmpty() ? null : map((Object[]) rows.getFirst());
    }

    private Snapshot require(UUID projectId, String type, String key, boolean lock) {
        List<?> rows =
                em.createNativeQuery(
                                FIELDS
                                        + "WHERE project_id=:projectId AND result_type=:type "
                                        + "AND idempotency_key=:key"
                                        + (lock ? " FOR UPDATE" : ""))
                        .setParameter("projectId", projectId)
                        .setParameter("type", type)
                        .setParameter("key", key)
                        .getResultList();
        if (rows.size() != 1) throw new IllegalStateException("Research result was not reserved");
        return map((Object[]) rows.getFirst());
    }

    private Snapshot byId(UUID id, boolean lock) {
        List<?> rows =
                em.createNativeQuery(FIELDS + "WHERE id=:id" + (lock ? " FOR UPDATE" : ""))
                        .setParameter("id", id)
                        .getResultList();
        if (rows.size() != 1) throw new IllegalStateException("Research result was not found");
        return map((Object[]) rows.getFirst());
    }

    private static Snapshot map(Object[] row) {
        return new Snapshot(
                (UUID) row[0],
                (UUID) row[1],
                (UUID) row[2],
                (UUID) row[3],
                (String) row[4],
                (String) row[5],
                (String) row[6],
                (String) row[7],
                row[8] == null ? null : row[8].toString(),
                (String) row[9],
                (String) row[10],
                toInstant(row[11]));
    }

    private static Instant toInstant(Object value) {
        return value instanceof Instant instant ? instant : ((OffsetDateTime) value).toInstant();
    }

    private static final String FIELDS =
            "SELECT id, project_id, build_id, requested_by_member_id, result_type, "
                    + "idempotency_key, request_hash, status, payload_json, payload_hash, "
                    + "failure_code, created_at FROM research_result_snapshots ";

    public record Snapshot(
            UUID id,
            UUID projectId,
            UUID buildId,
            UUID memberId,
            String type,
            String idempotencyKey,
            String requestHash,
            String status,
            String payload,
            String payloadHash,
            String failureCode,
            Instant createdAt) {}

    public record Reservation(Snapshot snapshot, boolean executeProvider) {}
}
