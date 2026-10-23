package com.scigraphrag.core.modules.billing.repository;

import com.scigraphrag.core.modules.billing.entity.UsageEventEntity;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UsageEventJpaRepository extends JpaRepository<UsageEventEntity, UUID> {
    Optional<UsageEventEntity> findByAiJobId(UUID aiJobId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select usage from UsageEventEntity usage where usage.aiJobId = :aiJobId")
    Optional<UsageEventEntity> findByAiJobIdForUpdate(@Param("aiJobId") UUID aiJobId);
}
