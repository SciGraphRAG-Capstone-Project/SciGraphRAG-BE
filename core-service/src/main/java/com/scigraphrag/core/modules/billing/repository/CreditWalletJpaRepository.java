package com.scigraphrag.core.modules.billing.repository;

import com.scigraphrag.core.modules.billing.entity.CreditWalletEntity;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CreditWalletJpaRepository extends JpaRepository<CreditWalletEntity, UUID> {
    Optional<CreditWalletEntity> findByUserId(UUID userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select wallet from CreditWalletEntity wallet where wallet.userId = :userId")
    Optional<CreditWalletEntity> findByUserIdForUpdate(@Param("userId") UUID userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select wallet from CreditWalletEntity wallet where wallet.id = :id")
    Optional<CreditWalletEntity> findByIdForUpdate(@Param("id") UUID id);

    @Modifying
    @Query(
            value =
                    "INSERT INTO credit_wallets (id, user_id, available_balance, reserved_balance, version, updated_at) VALUES (:id, :userId, 0, 0, 0, :now) ON CONFLICT (user_id) DO NOTHING",
            nativeQuery = true)
    int insertEmpty(@Param("id") UUID id, @Param("userId") UUID userId, @Param("now") Instant now);
}
