package com.scigraphrag.core.modules.billing.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.integration.payment.PaymentProviderException;
import com.scigraphrag.core.integration.payment.PaymentProviderPort;
import java.net.URI;
import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest
@ActiveProfiles("test")
class PaymentServiceIT {
    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:17.11-alpine3.24");

    @DynamicPropertySource
    static void registerDatasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired private PaymentService service;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private FakeProvider provider;
    private UUID userId;
    private UUID planId;

    @BeforeEach
    void setUp() {
        jdbc.execute(
                "TRUNCATE audit_events, payment_transactions, plan_features, plans, entitlement_features, users CASCADE");
        provider.reset();
        userId = UUID.randomUUID();
        planId = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO users (id, normalized_email, display_name, system_role, status, created_at, updated_at) VALUES (?, ?, 'Researcher', 'RESEARCHER', 'ACTIVE', now(), now())",
                userId,
                userId + "@example.test");
        jdbc.update(
                "INSERT INTO plans (id, code, version_number, name, billing_period, price_amount, currency, included_credits, status, effective_from, created_at) VALUES (?, 'PRO', 1, 'Pro', 'MONTHLY', 99000, 'VND', 100, 'ACTIVE', ?, now())",
                planId,
                OffsetDateTime.now().minusDays(1));
    }

    @Test
    void persistsExactPlanCallsProviderOutsideTransactionAndReturnsOriginalOnRetry() {
        PaymentService.CheckoutDraft draft =
                new PaymentService.CheckoutDraft(
                        planId,
                        URI.create("http://localhost:5173/payment/success"),
                        URI.create("http://localhost:5173/payment/cancel"));

        PaymentService.PaymentView first =
                service.createCheckout(userId, "checkout-integration-key", draft);
        PaymentService.PaymentView retry =
                service.createCheckout(userId, "checkout-integration-key", draft);

        assertThat(retry).isEqualTo(first);
        assertThat(provider.calls()).isEqualTo(1);
        assertThat(provider.transactionWasActive()).isFalse();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT plan_id FROM payment_transactions WHERE id = ?",
                                UUID.class,
                                first.id()))
                .isEqualTo(planId);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT checkout_url FROM payment_transactions WHERE id = ?",
                                String.class,
                                first.id()))
                .isEqualTo("https://pay.payos.vn/web/test-link");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT length(request_hash) FROM payment_transactions WHERE id = ?",
                                Integer.class,
                                first.id()))
                .isEqualTo(64);

        assertThatThrownBy(
                        () ->
                                service.createCheckout(
                                        userId,
                                        "checkout-integration-key",
                                        new PaymentService.CheckoutDraft(
                                                planId,
                                                URI.create("http://localhost:5173/payment/changed"),
                                                draft.cancelUrl())))
                .isInstanceOf(ApiException.class)
                .hasMessage("Idempotency key was reused with a different request");
    }

    @Test
    void keepsUnknownProviderFailureReconcilableAndAudited() {
        provider.failNext();

        assertThatThrownBy(() -> service.createCheckout(userId, "checkout-unknown", draft()))
                .isInstanceOf(ApiException.class)
                .hasMessage("Payment provider outcome requires reconciliation");

        assertThat(paymentStatus()).isEqualTo("RECONCILIATION_REQUIRED");
        assertThat(reconciliationAuditCount()).isEqualTo(1);
    }

    @Test
    void persistsMismatchedProviderResponseAsReconcilableBeforeReturningConflict() {
        provider.mismatchNext();

        assertThatThrownBy(() -> service.createCheckout(userId, "checkout-mismatch", draft()))
                .isInstanceOf(ApiException.class)
                .hasMessage("Payment provider response did not match the pending payment");

        assertThat(paymentStatus()).isEqualTo("RECONCILIATION_REQUIRED");
        assertThat(reconciliationAuditCount()).isEqualTo(1);
    }

    private PaymentService.CheckoutDraft draft() {
        return new PaymentService.CheckoutDraft(
                planId,
                URI.create("http://localhost:5173/payment/success"),
                URI.create("http://localhost:5173/payment/cancel"));
    }

    private String paymentStatus() {
        return jdbc.queryForObject("SELECT status FROM payment_transactions", String.class);
    }

    private int reconciliationAuditCount() {
        return jdbc.queryForObject(
                "SELECT count(*) FROM audit_events WHERE action = 'PAYOS_CHECKOUT_RECONCILIATION_REQUIRED'",
                Integer.class);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestSupportConfiguration {
        @Bean
        JdbcTemplate jdbcTemplate(DataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }

        @Bean
        @Primary
        FakeProvider fakeProvider() {
            return new FakeProvider();
        }
    }

    static final class FakeProvider implements PaymentProviderPort {
        private final AtomicInteger calls = new AtomicInteger();
        private final AtomicBoolean transactionActive = new AtomicBoolean();
        private final AtomicBoolean fail = new AtomicBoolean();
        private final AtomicBoolean mismatch = new AtomicBoolean();

        @Override
        public CheckoutResult createCheckout(CheckoutCommand command) {
            calls.incrementAndGet();
            transactionActive.set(TransactionSynchronizationManager.isActualTransactionActive());
            if (fail.getAndSet(false)) {
                throw new PaymentProviderException("Simulated uncertain provider outcome");
            }
            return new CheckoutResult(
                    mismatch.getAndSet(false) ? command.orderCode() + 1 : command.orderCode(),
                    command.amount(),
                    "PENDING",
                    "test-link",
                    URI.create("https://pay.payos.vn/web/test-link"));
        }

        int calls() {
            return calls.get();
        }

        boolean transactionWasActive() {
            return transactionActive.get();
        }

        void failNext() {
            fail.set(true);
        }

        void mismatchNext() {
            mismatch.set(true);
        }

        void reset() {
            calls.set(0);
            transactionActive.set(false);
            fail.set(false);
            mismatch.set(false);
        }
    }
}
