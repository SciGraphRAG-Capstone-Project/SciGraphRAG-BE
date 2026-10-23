package com.scigraphrag.core.modules.audit.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "audit_events")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class AuditEventEntity {

    @Id private UUID id;

    @Column(name = "actor_user_id")
    private UUID actorUserId;

    @Column(name = "actor_member_id")
    private UUID actorMemberId;

    @Column(name = "project_id")
    private UUID projectId;

    @Column(nullable = false, length = 120)
    private String action;

    @Column(name = "target_type", length = 80)
    private String targetType;

    @Column(name = "target_id")
    private UUID targetId;

    @Column(name = "correlation_id")
    private UUID correlationId;

    @Column(length = 2000)
    private String reason;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "metadata_json", columnDefinition = "jsonb")
    private String metadataJson;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public static AuditEventEntity create(
            UUID actorUserId,
            UUID actorMemberId,
            UUID projectId,
            String action,
            String targetType,
            UUID targetId,
            String reason,
            Instant createdAt) {
        return new AuditEventEntity(
                UUID.randomUUID(),
                actorUserId,
                actorMemberId,
                projectId,
                action,
                targetType,
                targetId,
                null,
                reason,
                "{}",
                createdAt);
    }
}
