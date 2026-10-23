package com.scigraphrag.core.modules.billing.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.config.payment.PayosProperties;
import com.scigraphrag.core.config.security.CoreSecurityProperties;
import com.scigraphrag.core.integration.payment.PaymentProviderException;
import com.scigraphrag.core.integration.payment.PaymentProviderPort;
import com.scigraphrag.core.modules.billing.enums.BillingPeriod;
import com.scigraphrag.core.modules.billing.enums.PaymentStatus;
import com.scigraphrag.core.modules.billing.service.impl.PaymentServiceImpl;
import com.scigraphrag.core.modules.identity.enums.UserStatus;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class PaymentServiceTest {
    private static final Instant NOW = Instant.parse("2026-10-22T01:00:00Z");
    private static final UUID USER_ID = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa");
    private static final UUID PLAN_ID = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb");

    @Mock private PaymentPersistenceService persistence;
    @Mock private PlanService plans;
    @Mock private IdentityDirectoryService identities;
    @Mock private PaymentProviderPort provider;
    private PaymentService service;

    @BeforeEach
    void setUp() {
        PayosProperties payos =
                new PayosProperties(
                        URI.create("https://api-merchant.payos.vn"),
                        "client-id",
                        "api-key-value",
                        "checksum-key-value",
                        Duration.ofMinutes(15),
                        Duration.ofSeconds(1),
                        Duration.ofSeconds(2));
        CoreSecurityProperties security =
                new CoreSecurityProperties(
                        "issuer",
                        "audience",
                        "public",
                        "private",
                        "refresh",
                        "otp",
                        "google",
                        "https://google.example/jwks",
                        "https://app.example.test");
        service =
                new PaymentServiceImpl(
                        persistence,
                        plans,
                        identities,
                        provider,
                        payos,
                        security,
                        Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void createsCheckoutAndKeepsProviderCallOutsidePersistenceBoundary() {
        allowActiveUser();
        PaymentService.CheckoutDraft draft = draft("success", "cancel");
        when(persistence.findIdempotent(any(), any(), any())).thenReturn(Optional.empty());
        when(plans.selectPurchasableVersion(PLAN_ID)).thenReturn(plan("VND", "99000"));
        PaymentService.PaymentView pending = pending(null);
        when(persistence.prepare(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new PaymentPersistenceService.PreparedPayment(true, pending));
        when(provider.createCheckout(any()))
                .thenReturn(
                        new PaymentProviderPort.CheckoutResult(
                                123,
                                99000,
                                "PENDING",
                                "provider-link",
                                URI.create("https://pay.payos.vn/web/provider-link")));
        PaymentService.PaymentView completed =
                new PaymentService.PaymentView(
                        pending.id(),
                        pending.orderCode(),
                        PLAN_ID,
                        null,
                        pending.amount(),
                        "VND",
                        PaymentStatus.PENDING,
                        URI.create("https://pay.payos.vn/web/provider-link"),
                        pending.expiresAt(),
                        NOW,
                        null);
        when(persistence.attachCheckout(any(), any())).thenReturn(completed);

        PaymentService.PaymentView result =
                service.createCheckout(USER_ID, "checkout-key-001", draft);

        assertThat(result.checkoutUrl()).isEqualTo(completed.checkoutUrl());
        verify(provider).createCheckout(any());
        verify(persistence).attachCheckout(any(), any());
    }

    @Test
    void idempotentRetryReturnsOriginalWithoutPlanOrProviderCall() {
        allowActiveUser();
        PaymentService.PaymentView original =
                pending(URI.create("https://pay.payos.vn/web/original"));
        when(persistence.findIdempotent(any(), any(), any())).thenReturn(Optional.of(original));

        assertThat(service.createCheckout(USER_ID, "checkout-key-001", draft("success", "cancel")))
                .isSameAs(original);
        verify(plans, never()).selectPurchasableVersion(any());
        verify(provider, never()).createCheckout(any());
    }

    @Test
    void rejectsUntrustedRedirectAndMarksUncertainProviderOutcomeForReconciliation() {
        allowActiveUser();
        assertThatThrownBy(
                        () ->
                                service.createCheckout(
                                        USER_ID,
                                        "checkout-key-001",
                                        new PaymentService.CheckoutDraft(
                                                PLAN_ID,
                                                URI.create("https://evil.example/success"),
                                                URI.create("https://app.example.test/cancel"))))
                .isInstanceOf(ApiException.class)
                .hasMessage("Payment redirect URL must use the trusted web origin");

        PaymentService.CheckoutDraft draft = draft("success", "cancel");
        when(persistence.findIdempotent(any(), any(), any())).thenReturn(Optional.empty());
        when(plans.selectPurchasableVersion(PLAN_ID)).thenReturn(plan("VND", "99000"));
        when(persistence.prepare(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(new PaymentPersistenceService.PreparedPayment(true, pending(null)));
        when(provider.createCheckout(any())).thenThrow(new PaymentProviderException("timeout"));

        assertThatThrownBy(() -> service.createCheckout(USER_ID, "checkout-key-002", draft))
                .isInstanceOf(ApiException.class)
                .hasMessage("Payment provider outcome requires reconciliation");
        verify(persistence)
                .requireReconciliation(
                        any(), org.mockito.ArgumentMatchers.eq("PAYOS_CHECKOUT_UNCERTAIN"));
    }

    private void allowActiveUser() {
        when(identities.findById(USER_ID))
                .thenReturn(
                        Optional.of(
                                new IdentityDirectoryService.UserAccount(
                                        USER_ID,
                                        "researcher@example.test",
                                        "Researcher",
                                        UserStatus.ACTIVE)));
    }

    private PaymentService.CheckoutDraft draft(String returnPath, String cancelPath) {
        return new PaymentService.CheckoutDraft(
                PLAN_ID,
                URI.create("https://app.example.test/" + returnPath),
                URI.create("https://app.example.test/" + cancelPath));
    }

    private PlanService.PlanSelection plan(String currency, String amount) {
        return new PlanService.PlanSelection(
                PLAN_ID, "PRO", 1, BillingPeriod.MONTHLY, new BigDecimal(amount), currency, 100);
    }

    private PaymentService.PaymentView pending(URI checkoutUrl) {
        return new PaymentService.PaymentView(
                UUID.randomUUID(),
                "123",
                PLAN_ID,
                null,
                new BigDecimal("99000.0000"),
                "VND",
                PaymentStatus.PENDING,
                checkoutUrl,
                NOW.plusSeconds(900),
                NOW,
                null);
    }
}
