package com.scigraphrag.core.modules.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.config.messaging.CoreRabbitTopology;
import com.scigraphrag.core.modules.messaging.outbox.CoreOutboxPublisher;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(
        properties = {
            "core.messaging.enabled=true",
            "core.messaging.outbox-poll-delay=1h",
            "spring.rabbitmq.listener.simple.prefetch=1"
        })
@ActiveProfiles("test")
class CoreRabbitMessagingIT {
    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:17.11-alpine3.24");

    @Container
    static final RabbitMQContainer RABBIT =
            new RabbitMQContainer("rabbitmq:4.2.9-management-alpine");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.rabbitmq.host", RABBIT::getHost);
        registry.add("spring.rabbitmq.port", RABBIT::getAmqpPort);
        registry.add("spring.rabbitmq.username", RABBIT::getAdminUsername);
        registry.add("spring.rabbitmq.password", RABBIT::getAdminPassword);
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private RabbitTemplate rabbit;
    @Autowired private RabbitAdmin admin;
    @Autowired private CoreOutboxPublisher publisher;
    @Autowired private ObjectMapper objectMapper;

    @BeforeEach
    void clean() {
        jdbc.execute("TRUNCATE outbox_events, inbox_events CASCADE");
        admin.purgeQueue(CoreRabbitTopology.PROCESS_PAPER_QUEUE, true);
        admin.purgeQueue(CoreRabbitTopology.CORE_EVENT_QUEUE, true);
        admin.purgeQueue(CoreRabbitTopology.CORE_EVENT_DLQ, true);
    }

    @Test
    void publishesPersistentOutboxCommandAfterBrokerConfirm() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID aggregateId = UUID.randomUUID();
        String payload = "{\"messageId\":\"" + eventId + "\",\"messageType\":\"PROCESS_PAPER\"}";
        jdbc.update(
                "INSERT INTO outbox_events (id,event_id,aggregate_id,event_type,schema_version,"
                        + "payload_json,status,created_at) VALUES (?,?,?,?,1,?::jsonb,'PENDING',now())",
                UUID.randomUUID(),
                eventId,
                aggregateId,
                "PROCESS_PAPER",
                payload);

        publisher.publishPending();

        rabbit.setReceiveTimeout(Duration.ofSeconds(5).toMillis());
        Message delivered = rabbit.receive(CoreRabbitTopology.PROCESS_PAPER_QUEUE);
        assertThat(delivered).isNotNull();
        assertThat(delivered.getMessageProperties().getReceivedDeliveryMode())
                .isEqualTo(MessageDeliveryMode.PERSISTENT);
        assertThat(objectMapper.readTree(delivered.getBody()))
                .isEqualTo(objectMapper.readTree(payload));
        assertThat(
                        jdbc.queryForObject(
                                "SELECT status FROM outbox_events WHERE event_id=?",
                                String.class,
                                eventId))
                .isEqualTo("PUBLISHED");
    }

    @Test
    void malformedAiResultIsRejectedToCoreDeadLetterQueue() {
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        rabbit.send(
                CoreRabbitTopology.EVENT_EXCHANGE,
                CoreRabbitTopology.PAPER_PROCESSED_KEY,
                new Message("{}".getBytes(StandardCharsets.UTF_8), properties));

        rabbit.setReceiveTimeout(Duration.ofSeconds(5).toMillis());
        Message dead = rabbit.receive(CoreRabbitTopology.CORE_EVENT_DLQ);
        assertThat(dead).isNotNull();
        assertThat(dead.getMessageProperties().getReceivedRoutingKey())
                .isEqualTo(CoreRabbitTopology.CORE_EVENT_QUEUE);
    }
}
