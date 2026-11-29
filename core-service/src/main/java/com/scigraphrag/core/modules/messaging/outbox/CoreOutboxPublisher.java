package com.scigraphrag.core.modules.messaging.outbox;

import com.scigraphrag.core.config.messaging.CoreRabbitTopology;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "core.messaging.enabled", havingValue = "true", matchIfMissing = true)
public class CoreOutboxPublisher {
    private static final int BATCH_SIZE = 25;
    private final JdbcTemplate jdbc;
    private final RabbitTemplate rabbit;

    @Scheduled(fixedDelayString = "${core.messaging.outbox-poll-delay:1s}")
    public void publishPending() {
        for (OutboxMessage item : claim()) {
            try {
                publish(item);
                markPublished(item);
            } catch (RuntimeException failure) {
                markRetry(item.eventId());
            }
        }
    }

    @Transactional
    List<OutboxMessage> claim() {
        List<OutboxMessage> selected =
                jdbc.query(
                        "SELECT event_id, event_type, payload_json::text FROM outbox_events "
                                + "WHERE (status IN ('PENDING','RETRYING') AND "
                                + "(next_retry_at IS NULL OR next_retry_at <= now())) "
                                + "OR (status = 'PROCESSING' AND next_retry_at <= now()) "
                                + "ORDER BY created_at FOR UPDATE SKIP LOCKED LIMIT ?",
                        (rs, row) ->
                                new OutboxMessage(
                                        rs.getObject(1, UUID.class),
                                        rs.getString(2),
                                        rs.getString(3)),
                        BATCH_SIZE);
        for (OutboxMessage item : selected) {
            jdbc.update(
                    "UPDATE outbox_events SET status='PROCESSING', attempt_count=attempt_count+1, "
                            + "next_retry_at=now()+interval '30 seconds' WHERE event_id=?",
                    item.eventId());
        }
        return selected;
    }

    void publish(OutboxMessage item) {
        String routingKey = routingKey(item.eventType());
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setContentEncoding(StandardCharsets.UTF_8.name());
        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        properties.setMessageId(item.eventId().toString());
        Message message = new Message(item.payload().getBytes(StandardCharsets.UTF_8), properties);
        rabbit.invoke(
                operations -> {
                    operations.send(CoreRabbitTopology.TASK_EXCHANGE, routingKey, message);
                    operations.waitForConfirmsOrDie(5_000L);
                    return null;
                });
    }

    @Transactional
    void markPublished(OutboxMessage item) {
        jdbc.update(
                "UPDATE outbox_events SET status='PUBLISHED', published_at=now(), next_retry_at=NULL "
                        + "WHERE event_id=? AND status='PROCESSING'",
                item.eventId());
        if ("PROCESS_PAPER".equals(item.eventType())
                || "REPROCESS_PAPER".equals(item.eventType())) {
            jdbc.update(
                    "UPDATE paper_processing_runs r SET status='RUNNING' "
                            + "FROM outbox_events o WHERE o.event_id=? "
                            + "AND r.id=(o.payload_json->'data'->>'processingRunId')::uuid "
                            + "AND r.status='QUEUED'",
                    item.eventId());
            jdbc.update(
                    "UPDATE project_papers p SET status='PROCESSING' "
                            + "FROM outbox_events o WHERE o.event_id=? AND p.linked=true "
                            + "AND p.project_id=(o.payload_json->'data'->>'projectId')::uuid "
                            + "AND p.paper_id=(o.payload_json->'data'->>'paperId')::uuid "
                            + "AND p.status IN ('VALIDATING','READY','PARTIAL')",
                    item.eventId());
        }
    }

    @Transactional
    void markRetry(UUID eventId) {
        jdbc.update(
                "UPDATE outbox_events SET status='RETRYING', "
                        + "next_retry_at=now()+make_interval(secs => LEAST(300, "
                        + "CASE WHEN attempt_count <= 1 THEN 10 WHEN attempt_count = 2 THEN 60 ELSE 300 END)) "
                        + "WHERE event_id=? AND status='PROCESSING'",
                eventId);
    }

    static String routingKey(String eventType) {
        return switch (eventType) {
            case "PROCESS_PAPER", "REPROCESS_PAPER" -> CoreRabbitTopology.PROCESS_PAPER_KEY;
            case "BUILD_GRAPH", "REBUILD_GRAPH" -> CoreRabbitTopology.BUILD_GRAPH_KEY;
            default -> throw new IllegalArgumentException("Unsupported outbox event type");
        };
    }

    record OutboxMessage(UUID eventId, String eventType, String payload) {}
}
