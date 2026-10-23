package com.scigraphrag.core.modules.billing.repository;

import com.scigraphrag.core.modules.billing.entity.CreditLedgerEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CreditLedgerJpaRepository extends JpaRepository<CreditLedgerEntity, UUID> {
    Optional<CreditLedgerEntity> findByIdempotencyKey(String idempotencyKey);

    Page<CreditLedgerEntity> findAllByWalletIdOrderByCreatedAtDesc(
            UUID walletId, Pageable pageable);
}
