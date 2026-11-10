package com.scigraphrag.core.modules.project.repository;

import com.scigraphrag.core.modules.project.entity.OwnershipRecoveryCaseEntity;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OwnershipRecoveryCaseJpaRepository
        extends JpaRepository<OwnershipRecoveryCaseEntity, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select recovery from OwnershipRecoveryCaseEntity recovery where recovery.id = :id")
    Optional<OwnershipRecoveryCaseEntity> findByIdForUpdate(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
            "select recovery from OwnershipRecoveryCaseEntity recovery where recovery.projectId = :projectId and recovery.status in (com.scigraphrag.core.modules.project.enums.OwnershipRecoveryStatus.REQUESTED, com.scigraphrag.core.modules.project.enums.OwnershipRecoveryStatus.APPROVED)")
    Optional<OwnershipRecoveryCaseEntity> findOpenByProjectIdForUpdate(
            @Param("projectId") UUID projectId);
}
