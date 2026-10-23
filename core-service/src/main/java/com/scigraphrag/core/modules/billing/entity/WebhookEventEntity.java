package com.scigraphrag.core.modules.billing.entity;

import com.scigraphrag.core.modules.billing.enums.WebhookEventStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "webhook_events")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class WebhookEventEntity {
    @Id private UUID id;

    @Column(nullable = false, length = 64)
    private String provider;

    @Column(name = "provider_event_id", nullable = false, length = 300)
    private String providerEventId;

    @Column(name = "payload_hash", nullable = false, length = 128)
    private String payloadHash;

    @Column(nullable = false, length = 1000)
    private String signature;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private WebhookEventStatus status;

    @Column(name = "received_at", nullable = false)
    private Instant receivedAt;

    @Column(name = "processed_at")
    private Instant processedAt;

    @Column(name = "error_message", length = 1000)
    private String errorMessage;

    public void markProcessed(Instant now) {
        status = WebhookEventStatus.PROCESSED;
        processedAt = now;
        errorMessage = null;
    }

    public void requireReconciliation(String message, Instant now) {
        status = WebhookEventStatus.RECONCILIATION_REQUIRED;
        processedAt = now;
        errorMessage = message;
    }
}
