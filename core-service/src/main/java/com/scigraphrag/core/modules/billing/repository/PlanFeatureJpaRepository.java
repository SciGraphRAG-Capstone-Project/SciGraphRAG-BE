package com.scigraphrag.core.modules.billing.repository;

import com.scigraphrag.core.modules.billing.entity.PlanFeatureEntity;
import com.scigraphrag.core.modules.billing.entity.PlanFeatureId;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PlanFeatureJpaRepository extends JpaRepository<PlanFeatureEntity, PlanFeatureId> {
    @EntityGraph(attributePaths = "feature")
    List<PlanFeatureEntity> findAllByIdPlanIdIn(Collection<UUID> planIds);

    @EntityGraph(attributePaths = "feature")
    List<PlanFeatureEntity> findAllByIdPlanId(UUID planId);

    @EntityGraph(attributePaths = "feature")
    @Query(
            "select planFeature from PlanFeatureEntity planFeature where planFeature.id.planId = :planId and planFeature.feature.code = :featureCode")
    java.util.Optional<PlanFeatureEntity> findByPlanIdAndFeatureCode(
            @Param("planId") UUID planId, @Param("featureCode") String featureCode);
}
