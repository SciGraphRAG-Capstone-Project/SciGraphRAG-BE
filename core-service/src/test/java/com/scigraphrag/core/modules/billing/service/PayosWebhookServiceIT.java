package com.scigraphrag.core.modules.billing.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpStatus;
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
class PayosWebhookServiceIT {
    private static final String CHECKSUM_KEY = "test-only-checksum-key";

    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:17.11-alpine3.24");

    @DynamicPropertySource
    static void registerDatasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired private PayosWebhookService service;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        jdbc.execute(
                "TRUNCATE webhook_events, audit_events, payment_transactions, plan_features, plans, entitlement_features, users CASCADE");
        UUID userId = UUID.randomUUID();
        UUID planId = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO users (id, normalized_email, display_name, system_role, status, created_at, updated_at) VALUES (?, ?, 'Researcher', 'RESEARCHER', 'ACTIVE', now(), now())",
                userId,
                userId + "@example.test");
        jdbc.update(
                "INSERT INTO plans (id, code, version_number, name, billing_period, price_amount, currency, included_credits, status, effective_from, created_at) VALUES (?, 'PRO', 1, 'Pro', 'MONTHLY', 99000, 'VND', 100, 'ACTIVE', now() - interval '1 day', now())",
                planId);
        jdbc.update(
                "INSERT INTO payment_transactions (id, user_id, plan_id, provider, provider_order_code, provider_reference, amount, currency, status, idempotency_key, request_hash, checkout_url, expires_at, created_at, updated_at) VALUES (?, ?, ?, 'PAYOS', '123456', 'link-123', 99000, 'VND', 'PENDING', ?, ?, 'https://pay.payos.vn/web/link-123', now() + interval '15 minutes', now(), now())",
                UUID.randomUUID(),
                userId,
                planId,
                "checkout-" + UUID.randomUUID(),
                "a".repeat(64));
    }

    @Test
    void appliesVerifiedPaymentSuccessExactlyOnceAcrossDuplicateDelivery() throws Exception {
        byte[] body = body(99000, "bank-ref-1", true);

        service.receive(body);
        service.receive(body);

        assertThat(paymentStatus()).isEqualTo("SUCCEEDED");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM webhook_events WHERE provider_event_id = 'bank-ref-1'",
                                Integer.class))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT status FROM webhook_events WHERE provider_event_id = 'bank-ref-1'",
                                String.class))
                .isEqualTo("PROCESSED");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM audit_events WHERE action = 'PAYOS_PAYMENT_CONFIRMED'",
                                Integer.class))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM subscriptions WHERE status = 'ACTIVE'",
                                Integer.class))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM payment_transactions WHERE subscription_id IS NOT NULL",
                                Integer.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT available_balance FROM credit_wallets", Long.class))
                .isEqualTo(100L);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM credit_ledger WHERE entry_type = 'GRANT'",
                                Integer.class))
                .isEqualTo(1);
    }

    @Test
    void rejectsReusedProviderEventIdWithDifferentPayload() throws Exception {
        service.receive(body(99000, "bank-ref-reused", true));

        assertThatThrownBy(() -> service.receive(body(98000, "bank-ref-reused", true)))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        failure -> {
                            assertThat(failure.status()).isEqualTo(HttpStatus.CONFLICT);
                            assertThat(failure.errorCode())
                                    .isEqualTo(ErrorCode.IDEMPOTENCY_CONFLICT);
                        });

        assertThat(paymentStatus()).isEqualTo("SUCCEEDED");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM webhook_events WHERE provider_event_id = 'bank-ref-reused'",
                                Integer.class))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM audit_events WHERE action = 'PAYOS_WEBHOOK_IDEMPOTENCY_CONFLICT'",
                                Integer.class))
                .isEqualTo(1);
    }

    @Test
    void rejectsInvalidSignatureWithoutMutatingPayment() {
        byte[] body =
                rawBody(99000, "bank-ref-invalid", "0".repeat(64), true)
                        .getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> service.receive(body))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        failure -> {
                            assertThat(failure.status()).isEqualTo(HttpStatus.UNAUTHORIZED);
                            assertThat(failure.errorCode())
                                    .isEqualTo(ErrorCode.PAYMENT_SIGNATURE_INVALID);
                        });

        assertThat(paymentStatus()).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM subscriptions", Integer.class))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM credit_ledger", Integer.class))
                .isZero();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM webhook_events WHERE status = 'REJECTED'",
                                Integer.class))
                .isEqualTo(1);
    }

    @Test
    void quarantinesVerifiedAmountMismatchWithoutApplyingSuccess() throws Exception {
        byte[] body = body(98000, "bank-ref-mismatch", true);

        assertThatThrownBy(() -> service.receive(body))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        failure -> {
                            assertThat(failure.status()).isEqualTo(HttpStatus.CONFLICT);
                            assertThat(failure.errorCode())
                                    .isEqualTo(ErrorCode.PAYMENT_STATE_CONFLICT);
                        });

        assertThat(paymentStatus()).isEqualTo("RECONCILIATION_REQUIRED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM subscriptions", Integer.class))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM credit_ledger", Integer.class))
                .isZero();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT status FROM webhook_events WHERE provider_event_id = 'bank-ref-mismatch'",
                                String.class))
                .isEqualTo("RECONCILIATION_REQUIRED");
    }

    @Test
    void quarantinesVerifiedProviderReferenceMismatchWithoutApplyingSuccess() throws Exception {
        String canonical =
                "amount=99000&code=00&currency=VND&desc=Success&description=SCIGRAPHRAG&orderCode=123456&paymentLinkId=link-other&reference=bank-ref-reference-mismatch";
        byte[] body =
                rawBody(99000, "bank-ref-reference-mismatch", signature(canonical), true)
                        .replace("link-123", "link-other")
                        .getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> service.receive(body))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        failure ->
                                assertThat(failure.errorCode())
                                        .isEqualTo(ErrorCode.PAYMENT_STATE_CONFLICT));

        assertThat(paymentStatus()).isEqualTo("RECONCILIATION_REQUIRED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM subscriptions", Integer.class))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM credit_ledger", Integer.class))
                .isZero();
    }

    @Test
    void recoversUncertainPaymentOnlyFromMatchingVerifiedSuccessEvidence() throws Exception {
        jdbc.update(
                "UPDATE payment_transactions SET status = 'RECONCILIATION_REQUIRED', provider_reference = NULL, failure_code = 'PAYOS_CHECKOUT_UNCERTAIN'");
        byte[] body = body(99000, "bank-ref-reconciled", true);

        service.receive(body);
        service.receive(body);

        assertThat(paymentStatus()).isEqualTo("SUCCEEDED");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT provider_reference FROM payment_transactions",
                                String.class))
                .isEqualTo("link-123");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM audit_events WHERE action = 'PAYOS_PAYMENT_RECONCILED'",
                                Integer.class))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM subscriptions", Integer.class))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM credit_ledger WHERE entry_type = 'GRANT'",
                                Integer.class))
                .isEqualTo(1);
    }

    @Test
    void keepsNonSuccessfulVerifiedOutcomeUncertainWithoutBusinessEffects() throws Exception {
        assertThatThrownBy(() -> service.receive(body(99000, "bank-ref-unknown", false)))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        failure ->
                                assertThat(failure.errorCode())
                                        .isEqualTo(ErrorCode.PAYMENT_STATE_CONFLICT));

        assertThat(paymentStatus()).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM subscriptions", Integer.class))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM credit_ledger", Integer.class))
                .isZero();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM audit_events WHERE action = 'PAYOS_WEBHOOK_RECONCILIATION_REQUIRED'",
                                Integer.class))
                .isEqualTo(1);
    }

    private String paymentStatus() {
        return jdbc.queryForObject(
                "SELECT status FROM payment_transactions WHERE provider_order_code = '123456'",
                String.class);
    }

    private byte[] body(long amount, String reference, boolean successful) throws Exception {
        String canonical =
                "amount="
                        + amount
                        + "&code=00&currency=VND&desc=Success&description=SCIGRAPHRAG&orderCode=123456&paymentLinkId=link-123&reference="
                        + reference;
        return rawBody(amount, reference, signature(canonical), successful)
                .getBytes(StandardCharsets.UTF_8);
    }

    private String rawBody(long amount, String reference, String signature, boolean successful) {
        return """
                {"code":"00","desc":"success","success":%s,"data":{"reference":"%s","paymentLinkId":"link-123","amount":%d,"orderCode":123456,"description":"SCIGRAPHRAG","currency":"VND","code":"00","desc":"Success"},"signature":"%s"}
                """
                .formatted(successful, reference, amount, signature);
    }

    private String signature(String canonical) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(CHECKSUM_KEY.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestSupportConfiguration {
        @Bean
        JdbcTemplate jdbcTemplate(DataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }
    }
}
