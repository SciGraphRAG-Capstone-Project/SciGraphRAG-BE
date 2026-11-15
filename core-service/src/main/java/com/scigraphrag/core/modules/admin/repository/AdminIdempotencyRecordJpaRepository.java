package com.scigraphrag.core.modules.admin.repository;

import com.scigraphrag.core.modules.admin.entity.AdminIdempotencyRecordEntity;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AdminIdempotencyRecordJpaRepository
        extends JpaRepository<AdminIdempotencyRecordEntity, UUID> {
    Optional<AdminIdempotencyRecordEntity> findByActorUserIdAndOperationAndIdempotencyKey(
            UUID actorUserId, String operation, String idempotencyKey);
}
