package com.scigraphrag.core.modules.billing.repository;

import com.scigraphrag.core.modules.billing.entity.PlanEntity;
import com.scigraphrag.core.modules.billing.enums.PlanStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PlanJpaRepository extends JpaRepository<PlanEntity, UUID> {
    @Query(
            """
            select plan from PlanEntity plan
            where plan.status = :status
              and plan.effectiveFrom <= :now
              and (plan.effectiveUntil is null or plan.effectiveUntil > :now)
            order by plan.code asc, plan.versionNumber desc
            """)
    List<PlanEntity> findAllAvailable(
            @Param("status") PlanStatus status, @Param("now") Instant now);

    @Query(
            """
            select plan from PlanEntity plan
            where plan.id = :id
              and plan.status = :status
              and plan.effectiveFrom <= :now
              and (plan.effectiveUntil is null or plan.effectiveUntil > :now)
            """)
    Optional<PlanEntity> findAvailableById(
            @Param("id") UUID id, @Param("status") PlanStatus status, @Param("now") Instant now);
}
