package com.scigraphrag.core.modules.messaging.outbox;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import java.time.OffsetDateTime;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class TransactionalEventStore {

    private final JdbcTemplate jdbcTemplate;

    public void append(UUID eventId, UUID aggregateId, String eventType, String payloadJson) {
        jdbcTemplate.update(
                "INSERT INTO outbox_events (id, event_id, aggregate_id, event_type, schema_version, payload_json, status, created_at) VALUES (?, ?, ?, ?, 1, ?::jsonb, 'PENDING', ?) ON CONFLICT (event_id) DO NOTHING",
                UUID.randomUUID(),
                eventId,
                aggregateId,
                eventType,
                payloadJson,
                OffsetDateTime.now());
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
        if (inserted == 1) return true;
        String existingHash =
                jdbcTemplate.queryForObject(
                        "SELECT payload_hash FROM inbox_events WHERE message_id = ?",
                        String.class,
                        messageId);
        if (!java.security.MessageDigest.isEqual(
                payloadHash.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                existingHash.getBytes(java.nio.charset.StandardCharsets.UTF_8))) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.IDEMPOTENCY_CONFLICT,
                    "Message identity conflicts with existing payload");
        }
        return false;
    }

    @Transactional
    public void markInboxProcessed(UUID messageId) {
        jdbcTemplate.update(
                "UPDATE inbox_events SET status = 'PROCESSED', processed_at = ? WHERE message_id = ? AND status IN ('RECEIVED', 'PROCESSING')",
                OffsetDateTime.now(),
                messageId);
    }
}
