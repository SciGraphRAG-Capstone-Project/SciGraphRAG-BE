package com.scigraphrag.core.modules.billing.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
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
class CreditServiceIT {
    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:17.11-alpine3.24");

    @DynamicPropertySource
    static void registerDatasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired private CreditService service;
    @Autowired private JdbcTemplate jdbc;

    private UUID userId;
    private UUID projectId;
    private UUID memberId;
    private UUID featureId;

    @BeforeEach
    void setUp() {
        jdbc.execute(
                "TRUNCATE usage_events, credit_ledger, credit_wallets, ai_jobs, project_members, projects, entitlement_features, users CASCADE");
        OffsetDateTime now = OffsetDateTime.now();
        userId = UUID.randomUUID();
        projectId = UUID.randomUUID();
        memberId = UUID.randomUUID();
        featureId = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO users (id, normalized_email, display_name, system_role, status, created_at, updated_at) VALUES (?, ?, 'Owner', 'RESEARCHER', 'ACTIVE', ?, ?)",
                userId,
                userId + "@example.test",
                now,
                now);
        jdbc.update(
                "INSERT INTO projects (id, name, status, created_by_user_id, created_at, updated_at) VALUES (?, 'Project', 'ACTIVE', ?, ?, ?)",
                projectId,
                userId,
                now,
                now);
        jdbc.update(
                "INSERT INTO project_members (id, project_id, user_id, role, status, joined_at) VALUES (?, ?, ?, 'OWNER', 'ACTIVE', ?)",
                memberId,
                projectId,
                userId,
                now);
        jdbc.update(
                "INSERT INTO entitlement_features (id, code, name, metered, active, created_at) VALUES (?, 'GRAPH_BUILD', 'Graph build', true, true, ?)",
                featureId,
                now);
    }

    @Test
    void grantCorrectionAndDuplicateRequestAreExact() {
        UUID paymentId = UUID.randomUUID();
        service.grant(userId, BigDecimal.TEN, paymentId, "grant-key-123");
        service.grant(userId, BigDecimal.TEN, paymentId, "grant-key-123");
        service.correct(
                userId,
                userId,
                BigDecimal.valueOf(-3),
                UUID.randomUUID(),
                "adjust-key-123",
                "Approved correction");

        assertThat(service.getWallet(userId).availableBalance()).isEqualTo(7);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM credit_ledger", Integer.class))
                .isEqualTo(2);
        assertThatThrownBy(
                        () ->
                                service.grant(
                                        userId, BigDecimal.valueOf(11), paymentId, "grant-key-123"))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        failure ->
                                assertThat(failure.errorCode())
                                        .isEqualTo(ErrorCode.IDEMPOTENCY_CONFLICT));
    }

    @Test
    void reservesSettlesAndReleasesExactlyOnce() {
        service.grant(userId, BigDecimal.TEN, UUID.randomUUID(), "grant-key-456");
        UUID firstJob = insertJob("job-one");
        var reservation = reservation(firstJob, 7, "reserve-key-123");
        service.reserveUsage(reservation);
        service.reserveUsage(reservation);
        service.settleUsage(firstJob, BigDecimal.valueOf(5), "settle-key-123");
        service.settleUsage(firstJob, BigDecimal.valueOf(5), "settle-key-456");

        assertThat(service.getWallet(userId))
                .satisfies(
                        wallet -> {
                            assertThat(wallet.availableBalance()).isEqualTo(5);
                            assertThat(wallet.reservedBalance()).isZero();
                        });

        UUID secondJob = insertJob("job-two");
        service.reserveUsage(reservation(secondJob, 4, "reserve-key-456"));
        service.releaseUsage(secondJob, "release-key-123");
        service.releaseUsage(secondJob, "release-key-456");

        UUID zeroCostJob = insertJob("job-zero-cost");
        service.reserveUsage(reservation(zeroCostJob, 3, "reserve-key-zero-cost"));
        service.settleUsage(zeroCostJob, BigDecimal.ZERO, "settle-key-zero-cost");

        assertThat(service.getWallet(userId).availableBalance()).isEqualTo(5);
        assertThat(service.getWallet(userId).reservedBalance()).isZero();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM usage_events WHERE status IN ('CONSUMED', 'RELEASED')",
                                Integer.class))
                .isEqualTo(3);
    }

    @Test
    void concurrentReservationsCannotOverspendOrDoubleLedger() throws Exception {
        service.grant(userId, BigDecimal.TEN, UUID.randomUUID(), "grant-key-789");
        UUID firstJob = insertJob("concurrent-one");
        UUID secondJob = insertJob("concurrent-two");
        List<Callable<Boolean>> calls =
                List.of(
                        () -> reserveResult(firstJob, "reserve-concurrent-1"),
                        () -> reserveResult(secondJob, "reserve-concurrent-2"));

        try (var executor = Executors.newFixedThreadPool(2)) {
            var results = executor.invokeAll(calls);
            assertThat(results.get(0).get() ^ results.get(1).get()).isTrue();
        }

        assertThat(service.getWallet(userId))
                .satisfies(
                        wallet -> {
                            assertThat(wallet.availableBalance()).isEqualTo(3);
                            assertThat(wallet.reservedBalance()).isEqualTo(7);
                        });
        assertThat(jdbc.queryForObject("SELECT count(*) FROM usage_events", Integer.class))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM credit_ledger WHERE entry_type = 'RESERVE'",
                                Integer.class))
                .isEqualTo(1);
    }

    private boolean reserveResult(UUID jobId, String key) {
        try {
            service.reserveUsage(reservation(jobId, 7, key));
            return true;
        } catch (ApiException failure) {
            assertThat(failure.errorCode()).isEqualTo(ErrorCode.INSUFFICIENT_CREDITS);
            return false;
        }
    }

    private CreditService.UsageReservation reservation(UUID jobId, long amount, String key) {
        return new CreditService.UsageReservation(
                jobId, projectId, userId, memberId, featureId, BigDecimal.valueOf(amount), key);
    }

    private UUID insertJob(String key) {
        UUID jobId = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO ai_jobs (id, project_id, requested_by_member_id, job_type, target_type, target_id, correlation_id, idempotency_key, status, created_at) VALUES (?, ?, ?, 'GRAPH_BUILD', 'PROJECT', ?, ?, ?, 'CREATED', now())",
                jobId,
                projectId,
                memberId,
                projectId,
                UUID.randomUUID(),
                key);
        return jobId;
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestSupportConfiguration {
        @Bean
        JdbcTemplate jdbcTemplate(DataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }
    }
}
