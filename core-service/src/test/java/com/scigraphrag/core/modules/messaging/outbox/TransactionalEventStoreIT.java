package com.scigraphrag.core.modules.messaging.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest
@ActiveProfiles("test")
class TransactionalEventStoreIT {

    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:17.11-alpine3.24");

    @DynamicPropertySource
    static void registerDatasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private TransactionalEventStore eventStore;

    @BeforeEach
    void clean() {
        jdbcTemplate.execute("TRUNCATE outbox_events, inbox_events, audit_events CASCADE");
    }

    @Test
    void businessAndOutboxAreAtomicAndEventIdIsIdempotent() {
        UUID eventId = UUID.randomUUID();
        UUID aggregateId = UUID.randomUUID();
        eventStore.appendAuditAndOutbox(
                UUID.randomUUID(),
                eventId,
                "CREATED",
                aggregateId,
                "test.created",
                "{\"ok\":true}");

        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM audit_events", Integer.class))
                .isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM outbox_events", Integer.class))
                .isEqualTo(1);

        assertThatThrownBy(
                        () ->
                                eventStore.appendAuditAndOutbox(
                                        UUID.randomUUID(),
                                        eventId,
                                        "DUPLICATE",
                                        aggregateId,
                                        "test.duplicate",
                                        "{}"))
                .isInstanceOf(DataAccessException.class);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM audit_events", Integer.class))
                .isEqualTo(1);
    }

    @Test
    void inboxClaimIsDeduplicatedAndProcessedAfterClaim() {
        UUID messageId = UUID.randomUUID();
        assertThat(eventStore.claimInbox(messageId, "test.result", "worker", "hash")).isTrue();
        assertThat(eventStore.claimInbox(messageId, "test.result", "worker", "hash")).isFalse();
        assertThatThrownBy(
                        () ->
                                eventStore.claimInbox(
                                        messageId, "test.result", "worker", "different-hash"))
                .hasMessage("Message identity conflicts with existing payload");
        eventStore.markInboxProcessed(messageId);
        assertThat(
                        jdbcTemplate.queryForObject(
                                "SELECT status FROM inbox_events WHERE message_id = ?",
                                String.class,
                                messageId))
                .isEqualTo("PROCESSED");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestSupportConfiguration {
        @Bean
        JdbcTemplate jdbcTemplate(DataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }
    }
}
