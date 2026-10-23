package com.scigraphrag.core.modules.billing.repository;

import com.scigraphrag.core.modules.billing.entity.SubscriptionEntity;
import com.scigraphrag.core.modules.billing.enums.SubscriptionStatus;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SubscriptionJpaRepository extends JpaRepository<SubscriptionEntity, UUID> {
    @Query(
            "select subscription from SubscriptionEntity subscription where subscription.userId = :userId and subscription.status in :statuses")
    Optional<SubscriptionEntity> findCurrentByUserId(
            @Param("userId") UUID userId,
            @Param("statuses") Collection<SubscriptionStatus> statuses);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
            "select subscription from SubscriptionEntity subscription where subscription.userId = :userId and subscription.status in :statuses")
    Optional<SubscriptionEntity> findCurrentByUserIdForUpdate(
            @Param("userId") UUID userId,
            @Param("statuses") Collection<SubscriptionStatus> statuses);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
            "select subscription from SubscriptionEntity subscription where subscription.status in :statuses and subscription.periodEnd <= :now")
    List<SubscriptionEntity> findExpiredForUpdate(
            @Param("statuses") Collection<SubscriptionStatus> statuses, @Param("now") Instant now);
}
