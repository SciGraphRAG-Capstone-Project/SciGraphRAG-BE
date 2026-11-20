package com.scigraphrag.core.modules.project.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "admin_idempotency_records")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AdminIdempotencyRecordEntity {
    @Id private UUID id;

    @Column(name = "actor_user_id", nullable = false)
    private UUID actorUserId;

    @Column(nullable = false, length = 120)
    private String operation;

    @Column(name = "idempotency_key", nullable = false, length = 200)
    private String idempotencyKey;

    @Column(name = "request_hash", nullable = false, length = 128)
    private String requestHash;

    @Column(name = "resource_id", nullable = false)
    private UUID resourceId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public static AdminIdempotencyRecordEntity create(
            UUID actorUserId,
            String operation,
            String idempotencyKey,
            String requestHash,
            UUID resourceId,
            Instant createdAt) {
        AdminIdempotencyRecordEntity value = new AdminIdempotencyRecordEntity();
        value.id = UUID.randomUUID();
        value.actorUserId = actorUserId;
        value.operation = operation;
        value.idempotencyKey = idempotencyKey;
        value.requestHash = requestHash;
        value.resourceId = resourceId;
        value.createdAt = createdAt;
        return value;
    }
}
