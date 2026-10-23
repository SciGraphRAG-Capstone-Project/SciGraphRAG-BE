package com.scigraphrag.core.modules.billing.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scigraphrag.core.common.exception.ApiException;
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
class PlanServiceIT {
    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:17.11-alpine3.24");

    @DynamicPropertySource
    static void registerDatasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired private PlanService service;
    @Autowired private JdbcTemplate jdbc;
    private UUID featureId;

    @BeforeEach
    void setUp() {
        jdbc.execute("TRUNCATE plan_features, plans, entitlement_features CASCADE");
        featureId = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO entitlement_features (id, code, name, metered, active, created_at) VALUES (?, 'GRAPH_BUILD', 'Graph build', true, true, now())",
                featureId);
    }

    @Test
    void readsOnlyActiveEffectiveVersionsAndKeepsExactSelectedVersion() {
        UUID selectedId = UUID.randomUUID();
        UUID futureId = UUID.randomUUID();
        UUID retiredId = UUID.randomUUID();
        insertPlan(
                selectedId, 1, "ACTIVE", OffsetDateTime.now().minusDays(1), null, "99000", "100");
        insertPlan(futureId, 2, "ACTIVE", OffsetDateTime.now().plusDays(1), null, "199000", "500");
        insertPlan(
                retiredId, 3, "RETIRED", OffsetDateTime.now().minusDays(1), null, "299000", "900");
        jdbc.update(
                "INSERT INTO plan_features (plan_id, feature_id, enabled, quota, unit_cost, cost_rule_json) VALUES (?, ?, true, 10, 5, CAST(? AS jsonb))",
                selectedId,
                featureId,
                "{\"quotaPeriod\":\"MONTH\"}");

        PlanService.PlanSelection selected = service.selectPurchasableVersion(selectedId);
        assertThat(service.listActivePlans())
                .extracting(PlanService.PlanView::id)
                .containsExactly(selectedId);

        UUID newerId = UUID.randomUUID();
        insertPlan(
                newerId, 4, "ACTIVE", OffsetDateTime.now().minusHours(1), null, "399000", "1200");

        assertThat(selected.planId()).isEqualTo(selectedId);
        assertThat(selected.versionNumber()).isEqualTo(1);
        assertThat(selected.priceAmount()).isEqualByComparingTo("99000.0000");
        assertThat(service.listActivePlans())
                .extracting(PlanService.PlanView::id)
                .containsExactly(newerId, selectedId);
        assertThatThrownBy(() -> service.selectPurchasableVersion(futureId))
                .isInstanceOf(ApiException.class)
                .hasMessage("Plan version is not available");
    }

    private void insertPlan(
            UUID id,
            int version,
            String status,
            OffsetDateTime effectiveFrom,
            OffsetDateTime effectiveUntil,
            String price,
            String credits) {
        jdbc.update(
                "INSERT INTO plans (id, code, version_number, name, billing_period, price_amount, currency, included_credits, status, effective_from, effective_until, created_at) VALUES (?, 'PRO', ?, 'Pro', 'MONTHLY', CAST(? AS numeric), 'VND', CAST(? AS numeric), ?, ?, ?, now())",
                id,
                version,
                price,
                credits,
                status,
                effectiveFrom,
                effectiveUntil);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestSupportConfiguration {
        @Bean
        JdbcTemplate jdbcTemplate(DataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }
    }
}
