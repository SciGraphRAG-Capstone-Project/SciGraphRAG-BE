package com.scigraphrag.core.modules.billing.service;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.integration.payment.payos.PayosWebhookVerifier.VerifiedWebhook;
import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.billing.entity.PaymentTransactionEntity;
import com.scigraphrag.core.modules.billing.entity.WebhookEventEntity;
import com.scigraphrag.core.modules.billing.enums.PaymentStatus;
import com.scigraphrag.core.modules.billing.enums.WebhookEventStatus;
import com.scigraphrag.core.modules.billing.repository.PaymentTransactionJpaRepository;
import com.scigraphrag.core.modules.billing.repository.PlanJpaRepository;
import com.scigraphrag.core.modules.billing.repository.WebhookEventJpaRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class WebhookPersistenceService {
    private final WebhookEventJpaRepository events;
    private final PaymentTransactionJpaRepository payments;
    private final PlanJpaRepository plans;
    private final SubscriptionService subscriptions;
    private final CreditService credits;
    private final AuditService audit;
    private final Clock clock;

    @Transactional
    public boolean recordRejected(String payloadHash, String signature, String reason) {
        String eventId = "INVALID:" + payloadHash;
        int inserted =
                events.insertEvent(
                        UUID.randomUUID(),
                        eventId,
                        payloadHash,
                        signature,
                        WebhookEventStatus.REJECTED.name(),
                        clock.instant());
        if (inserted == 1) {
            audit.record(null, null, null, "PAYOS_WEBHOOK_REJECTED", "WEBHOOK_EVENT", null, reason);
        }
        return inserted == 1;
    }

    @Transactional
    public ApplyResult apply(VerifiedWebhook webhook) {
        Instant now = clock.instant();
        events.insertEvent(
                UUID.randomUUID(),
                webhook.providerEventId(),
                webhook.payloadHash(),
                webhook.signature(),
                WebhookEventStatus.RECEIVED.name(),
                now);
        WebhookEventEntity event =
                events.findPayosEventForUpdate(webhook.providerEventId())
                        .orElseThrow(
                                () -> new IllegalStateException("Webhook event was not stored"));
        if (!event.getPayloadHash().equals(webhook.payloadHash())) {
            audit.record(
                    null,
                    null,
                    null,
                    "PAYOS_WEBHOOK_IDEMPOTENCY_CONFLICT",
                    "WEBHOOK_EVENT",
                    event.getId(),
                    "Provider event ID was reused with a different payload");
            return ApplyResult.conflictResult(
                    ErrorCode.IDEMPOTENCY_CONFLICT,
                    "Provider event ID was reused with a different payload");
        }
        if (event.getStatus() == WebhookEventStatus.PROCESSED) {
            return ApplyResult.acceptedResult();
        }
        if (event.getStatus() != WebhookEventStatus.RECEIVED
                && event.getStatus() != WebhookEventStatus.RECONCILIATION_REQUIRED) {
            return ApplyResult.conflictResult(
                    ErrorCode.PAYMENT_STATE_CONFLICT, "Webhook event requires reconciliation");
        }

        PaymentTransactionEntity payment =
                payments.findPayosOrderForUpdate(webhook.orderCode()).orElse(null);
        if (payment == null) {
            return reconciliation(event, null, "Payment order was not found", now);
        }
        boolean reconciling = payment.getStatus() == PaymentStatus.RECONCILIATION_REQUIRED;
        String mismatch = mismatch(payment, webhook, reconciling);
        if (mismatch != null) {
            payment.requireReconciliation("PAYOS_WEBHOOK_MISMATCH", mismatch, now);
            return reconciliation(event, payment.getId(), mismatch, now);
        }
        if (!webhook.successful()) {
            return reconciliation(
                    event, payment.getId(), "Provider outcome was not successful", now);
        }
        if (payment.getStatus() == PaymentStatus.SUCCEEDED) {
            event.markProcessed(now);
            return ApplyResult.acceptedResult();
        }
        if (payment.getStatus() != PaymentStatus.PENDING && !reconciling) {
            return reconciliation(event, payment.getId(), "Payment is not in a payable state", now);
        }

        if (payment.getProviderReference() == null) {
            payment.attachReconciliationEvidence(webhook.paymentLinkId(), now);
        }
        payment.markSucceeded(now);
        payment.attachSubscription(
                subscriptions.activateFromPayment(payment.getUserId(), payment.getPlanId(), now),
                now);
        var selectedPlan =
                plans.findById(payment.getPlanId())
                        .orElseThrow(
                                () ->
                                        new IllegalStateException(
                                                "Verified payment plan version was not found"));
        if (selectedPlan.getIncludedCredits().signum() > 0) {
            credits.grant(
                    payment.getUserId(),
                    selectedPlan.getIncludedCredits(),
                    payment.getId(),
                    "payment-credit:" + payment.getId());
        }
        event.markProcessed(now);
        audit.record(
                null,
                null,
                null,
                reconciling ? "PAYOS_PAYMENT_RECONCILED" : "PAYOS_PAYMENT_CONFIRMED",
                "PAYMENT_TRANSACTION",
                payment.getId(),
                reconciling
                        ? "Verified PayOS evidence reconciled the payment"
                        : "Verified PayOS webhook applied");
        return ApplyResult.acceptedResult();
    }

    private String mismatch(
            PaymentTransactionEntity payment,
            VerifiedWebhook webhook,
            boolean allowMissingProviderReference) {
        if (payment.getAmount().compareTo(BigDecimal.valueOf(webhook.amount())) != 0) {
            return "Payment amount did not match";
        }
        if (!payment.getCurrency().trim().equals(webhook.currency())) {
            return "Payment currency did not match";
        }
        if ((payment.getProviderReference() == null && !allowMissingProviderReference)
                || (payment.getProviderReference() != null
                        && !payment.getProviderReference().equals(webhook.paymentLinkId()))) {
            return "Payment provider reference did not match";
        }
        return null;
    }

    private ApplyResult reconciliation(
            WebhookEventEntity event, UUID paymentId, String reason, Instant now) {
        event.requireReconciliation(reason, now);
        audit.record(
                null,
                null,
                null,
                "PAYOS_WEBHOOK_RECONCILIATION_REQUIRED",
                paymentId == null ? "WEBHOOK_EVENT" : "PAYMENT_TRANSACTION",
                paymentId == null ? event.getId() : paymentId,
                reason);
        return ApplyResult.conflictResult(ErrorCode.PAYMENT_STATE_CONFLICT, reason);
    }

    public record ApplyResult(boolean accepted, ErrorCode errorCode, String message) {
        static ApplyResult acceptedResult() {
            return new ApplyResult(true, null, null);
        }

        static ApplyResult conflictResult(ErrorCode errorCode, String message) {
            return new ApplyResult(false, errorCode, message);
        }
    }
}
