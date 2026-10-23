package com.scigraphrag.core.modules.billing.service;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.integration.payment.PaymentProviderPort;
import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.billing.entity.PaymentTransactionEntity;
import com.scigraphrag.core.modules.billing.enums.PaymentStatus;
import com.scigraphrag.core.modules.billing.repository.PaymentTransactionJpaRepository;
import com.scigraphrag.core.modules.billing.service.PlanService.PlanSelection;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class PaymentPersistenceService {
    private final PaymentTransactionJpaRepository payments;
    private final AuditService audit;
    private final Clock clock;

    @Transactional(readOnly = true)
    public Optional<PaymentService.PaymentView> findIdempotent(
            UUID userId, String idempotencyKey, String requestHash) {
        return payments.findByIdempotencyKey(idempotencyKey)
                .map(
                        payment -> {
                            verifyIdentity(payment, userId, requestHash);
                            if (payment.getCheckoutUrl() == null) {
                                throw conflict("Payment checkout initialization is still pending");
                            }
                            return view(payment);
                        });
    }

    @Transactional
    public PreparedPayment prepare(
            UUID paymentId,
            UUID userId,
            String idempotencyKey,
            String requestHash,
            String orderCode,
            Instant expiresAt,
            PlanSelection plan) {
        int inserted =
                payments.insertPending(
                        paymentId,
                        userId,
                        plan.planId(),
                        orderCode,
                        plan.priceAmount(),
                        plan.currency(),
                        idempotencyKey,
                        requestHash,
                        expiresAt,
                        clock.instant());
        PaymentTransactionEntity payment =
                payments.findByIdempotencyKey(idempotencyKey)
                        .orElseThrow(
                                () -> new IllegalStateException("Pending payment was not stored"));
        verifyIdentity(payment, userId, requestHash);
        if (inserted == 0) {
            if (payment.getCheckoutUrl() == null) {
                throw conflict("Payment checkout initialization is still pending");
            }
            return new PreparedPayment(false, view(payment));
        }
        return new PreparedPayment(true, view(payment));
    }

    @Transactional
    public PaymentService.PaymentView attachCheckout(
            UUID paymentId, PaymentProviderPort.CheckoutResult providerResult) {
        PaymentTransactionEntity payment =
                payments.findForUpdate(paymentId)
                        .orElseThrow(
                                () -> new IllegalStateException("Pending payment was not found"));
        if (payment.getStatus() != PaymentStatus.PENDING) {
            throw conflict("Payment is no longer pending");
        }
        if (!payment.getProviderOrderCode().equals(Long.toString(providerResult.orderCode()))
                || payment.getAmount().longValueExact() != providerResult.amount()) {
            payment.requireReconciliation(
                    "PROVIDER_RESPONSE_MISMATCH",
                    "Provider checkout response did not match",
                    clock.instant());
            audit.record(
                    payment.getUserId(),
                    null,
                    null,
                    "PAYOS_CHECKOUT_RECONCILIATION_REQUIRED",
                    "PAYMENT_TRANSACTION",
                    payment.getId(),
                    "Provider checkout response did not match the pending payment");
            return view(payment);
        }
        if (payment.getCheckoutUrl() == null) {
            payment.attachCheckout(
                    providerResult.providerReference(),
                    providerResult.checkoutUrl().toString(),
                    payment.getExpiresAt(),
                    clock.instant());
        }
        return view(payment);
    }

    @Transactional
    public void requireReconciliation(UUID paymentId, String failureCode) {
        payments.findForUpdate(paymentId)
                .filter(payment -> payment.getStatus() == PaymentStatus.PENDING)
                .ifPresent(
                        payment -> {
                            payment.requireReconciliation(
                                    failureCode,
                                    "Payment provider outcome requires reconciliation",
                                    clock.instant());
                            audit.record(
                                    payment.getUserId(),
                                    null,
                                    null,
                                    "PAYOS_CHECKOUT_RECONCILIATION_REQUIRED",
                                    "PAYMENT_TRANSACTION",
                                    payment.getId(),
                                    "Payment provider outcome requires reconciliation");
                        });
    }

    private void verifyIdentity(PaymentTransactionEntity payment, UUID userId, String requestHash) {
        if (!payment.getUserId().equals(userId) || !payment.getRequestHash().equals(requestHash)) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.IDEMPOTENCY_CONFLICT,
                    "Idempotency key was reused with a different request");
        }
    }

    private PaymentService.PaymentView view(PaymentTransactionEntity payment) {
        return new PaymentService.PaymentView(
                payment.getId(),
                payment.getProviderOrderCode(),
                payment.getPlanId(),
                payment.getSubscriptionId(),
                payment.getAmount(),
                payment.getCurrency().trim(),
                payment.getStatus(),
                payment.getCheckoutUrl() == null ? null : URI.create(payment.getCheckoutUrl()),
                payment.getExpiresAt(),
                payment.getCreatedAt(),
                payment.getCompletedAt());
    }

    private ApiException conflict(String message) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.PAYMENT_STATE_CONFLICT, message);
    }

    public record PreparedPayment(
            boolean providerCallRequired, PaymentService.PaymentView payment) {}
}
