package com.scigraphrag.core.modules.billing.repository;

import com.scigraphrag.core.modules.billing.entity.WebhookEventEntity;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface WebhookEventJpaRepository extends JpaRepository<WebhookEventEntity, UUID> {
    @Modifying
    @Query(
            value =
                    """
                    INSERT INTO webhook_events (
                        id, provider, provider_event_id, payload_hash, signature, status, received_at
                    ) VALUES (
                        :id, 'PAYOS', :providerEventId, :payloadHash, :signature, :status, :receivedAt
                    )
                    ON CONFLICT (provider, provider_event_id) DO NOTHING
                    """,
            nativeQuery = true)
    int insertEvent(
            @Param("id") UUID id,
            @Param("providerEventId") String providerEventId,
            @Param("payloadHash") String payloadHash,
            @Param("signature") String signature,
            @Param("status") String status,
            @Param("receivedAt") Instant receivedAt);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
            "select event from WebhookEventEntity event where event.provider = 'PAYOS' and event.providerEventId = :providerEventId")
    Optional<WebhookEventEntity> findPayosEventForUpdate(
            @Param("providerEventId") String providerEventId);
}
