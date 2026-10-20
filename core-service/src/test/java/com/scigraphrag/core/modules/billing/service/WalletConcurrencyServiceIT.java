package com.scigraphrag.core.modules.billing.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scigraphrag.core.modules.messaging.outbox.OutboxClaimService;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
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
class WalletConcurrencyServiceIT {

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
    @Autowired private WalletConcurrencyService walletConcurrencyService;
    @Autowired private OutboxClaimService outboxClaimService;

    @BeforeEach
    void clean() {
        jdbcTemplate.execute("TRUNCATE credit_wallets, users, outbox_events CASCADE");
    }

    @Test
    void walletReservationRequiresExpectedVersionAndSufficientBalance() {
        UUID userId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now();
        jdbcTemplate.update(
                "INSERT INTO users (id, normalized_email, display_name, system_role, status, created_at, updated_at) VALUES (?, ?, 'Test', 'RESEARCHER', 'ACTIVE', ?, ?)",
                userId,
                userId + "@example.test",
                now,
                now);
        UUID walletId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO credit_wallets (id, user_id, available_balance, reserved_balance, version, updated_at) VALUES (?, ?, 10, 0, 0, ?)",
                walletId,
                userId,
                now);

        assertThat(walletConcurrencyService.reserveWallet(walletId, BigDecimal.valueOf(4), 0))
                .isEqualTo(1);
        assertThatThrownBy(
                        () ->
                                walletConcurrencyService.reserveWallet(
                                        walletId, BigDecimal.valueOf(4), 0))
                .hasMessage("Wallet reservation conflicted");
        assertThatThrownBy(
                        () ->
                                walletConcurrencyService.reserveWallet(
                                        walletId, BigDecimal.valueOf(8), 1))
                .hasMessage("Wallet reservation conflicted");
        assertThat(
                        jdbcTemplate.queryForObject(
                                "SELECT version FROM credit_wallets WHERE id = ?",
                                Long.class,
                                walletId))
                .isEqualTo(1L);
    }

    @Test
    void outboxClaimTransitionsOnlyClaimableRows() {
        UUID eventId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO outbox_events (id, event_id, aggregate_id, event_type, schema_version, payload_json, status, created_at) VALUES (?, ?, ?, 'test', 1, '{}'::jsonb, 'PENDING', ?)",
                UUID.randomUUID(),
                eventId,
                UUID.randomUUID(),
                OffsetDateTime.now());
        assertThat(outboxClaimService.claimPendingOutbox(eventId)).isEqualTo(1);
        assertThat(outboxClaimService.claimPendingOutbox(eventId)).isEqualTo(0);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestSupportConfiguration {
        @Bean
        JdbcTemplate jdbcTemplate(DataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }
    }
}
