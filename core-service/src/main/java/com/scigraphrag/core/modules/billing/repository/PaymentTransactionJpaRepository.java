package com.scigraphrag.core.modules.billing.repository;

import com.scigraphrag.core.modules.billing.entity.PaymentTransactionEntity;
import jakarta.persistence.LockModeType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PaymentTransactionJpaRepository
        extends JpaRepository<PaymentTransactionEntity, UUID> {
    Optional<PaymentTransactionEntity> findByIdempotencyKey(String idempotencyKey);

    Optional<PaymentTransactionEntity> findByIdAndUserId(UUID id, UUID userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select payment from PaymentTransactionEntity payment where payment.id = :id")
    Optional<PaymentTransactionEntity> findForUpdate(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
            "select payment from PaymentTransactionEntity payment where payment.provider = 'PAYOS' and payment.providerOrderCode = :orderCode")
    Optional<PaymentTransactionEntity> findPayosOrderForUpdate(
            @Param("orderCode") String orderCode);

    @Modifying
    @Query(
            value =
                    """
                    INSERT INTO payment_transactions (
                        id, user_id, plan_id, provider, provider_order_code,
                        amount, currency, status, idempotency_key, request_hash,
                        expires_at, created_at, updated_at
                    ) VALUES (
                        :id, :userId, :planId, 'PAYOS', :orderCode,
                        :amount, :currency, 'PENDING', :idempotencyKey, :requestHash,
                        :expiresAt, :now, :now
                    )
                    ON CONFLICT (idempotency_key) DO NOTHING
                    """,
            nativeQuery = true)
    int insertPending(
            @Param("id") UUID id,
            @Param("userId") UUID userId,
            @Param("planId") UUID planId,
            @Param("orderCode") String orderCode,
            @Param("amount") BigDecimal amount,
            @Param("currency") String currency,
            @Param("idempotencyKey") String idempotencyKey,
            @Param("requestHash") String requestHash,
            @Param("expiresAt") Instant expiresAt,
            @Param("now") Instant now);
}
