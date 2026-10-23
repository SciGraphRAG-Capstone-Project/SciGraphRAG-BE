package com.scigraphrag.core.modules.billing.entity;

import com.scigraphrag.core.modules.billing.enums.PaymentStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "payment_transactions")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PaymentTransactionEntity {
    @Id private UUID id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "plan_id", nullable = false)
    private UUID planId;

    @Column(name = "subscription_id")
    private UUID subscriptionId;

    @Column(nullable = false, length = 64)
    private String provider;

    @Column(name = "provider_order_code", nullable = false, unique = true, length = 200)
    private String providerOrderCode;

    @Column(name = "provider_reference", length = 300)
    private String providerReference;

    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(nullable = false, length = 3)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private PaymentStatus status;

    @Column(name = "idempotency_key", nullable = false, unique = true, length = 200)
    private String idempotencyKey;

    @Column(name = "request_hash", nullable = false, length = 64)
    private String requestHash;

    @Column(name = "checkout_url", length = 1000)
    private String checkoutUrl;

    @Column(name = "expires_at")
    private Instant expiresAt;

    @Column(name = "failure_code", length = 120)
    private String failureCode;

    @Column(name = "failure_message", length = 1000)
    private String failureMessage;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    public void attachCheckout(
            String providerReference, String checkoutUrl, Instant expiresAt, Instant now) {
        this.providerReference = providerReference;
        this.checkoutUrl = checkoutUrl;
        this.expiresAt = expiresAt;
        this.updatedAt = now;
    }

    public void attachReconciliationEvidence(String providerReference, Instant now) {
        if (this.providerReference != null && !this.providerReference.equals(providerReference)) {
            throw new IllegalStateException("Payment provider reference is immutable");
        }
        this.providerReference = providerReference;
        this.updatedAt = now;
    }

    public void requireReconciliation(String failureCode, String failureMessage, Instant now) {
        this.status = PaymentStatus.RECONCILIATION_REQUIRED;
        this.failureCode = failureCode;
        this.failureMessage = failureMessage;
        this.updatedAt = now;
    }

    public void markSucceeded(Instant now) {
        this.status = PaymentStatus.SUCCEEDED;
        this.failureCode = null;
        this.failureMessage = null;
        this.updatedAt = now;
        this.completedAt = now;
    }

    public void attachSubscription(UUID subscriptionId, Instant now) {
        this.subscriptionId = subscriptionId;
        this.updatedAt = now;
    }
}
