package com.scigraphrag.core.modules.messaging.outbox;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TransactionalEventStore {

    private final JdbcTemplate jdbcTemplate;

    public TransactionalEventStore(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional
    public void appendAuditAndOutbox(
            UUID auditId,
            UUID eventId,
            String action,
            UUID aggregateId,
            String eventType,
            String payloadJson) {
        OffsetDateTime now = OffsetDateTime.now();
        jdbcTemplate.update(
                "INSERT INTO audit_events (id, action, target_id, created_at) VALUES (?, ?, ?, ?)",
                auditId,
                action,
                aggregateId,
                now);
        jdbcTemplate.update(
                "INSERT INTO outbox_events (id, event_id, aggregate_id, event_type, schema_version, payload_json, status, created_at) VALUES (?, ?, ?, ?, 1, ?::jsonb, 'PENDING', ?)",
                UUID.randomUUID(),
                eventId,
                aggregateId,
                eventType,
                payloadJson,
                now);
    }

    @Transactional
    public boolean claimInbox(
            UUID messageId, String messageType, String producer, String payloadHash) {
        int inserted =
                jdbcTemplate.update(
                        "INSERT INTO inbox_events (message_id, message_type, producer, schema_version, payload_hash, status, received_at) VALUES (?, ?, ?, 1, ?, 'RECEIVED', ?) ON CONFLICT (message_id) DO NOTHING",
                        messageId,
                        messageType,
                        producer,
                        payloadHash,
                        OffsetDateTime.now());
        return inserted == 1;
    }

    @Transactional
    public void markInboxProcessed(UUID messageId) {
        jdbcTemplate.update(
                "UPDATE inbox_events SET status = 'PROCESSED', processed_at = ? WHERE message_id = ? AND status IN ('RECEIVED', 'PROCESSING')",
                OffsetDateTime.now(),
                messageId);
    }
}
