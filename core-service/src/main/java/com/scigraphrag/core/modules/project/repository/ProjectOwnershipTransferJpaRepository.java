package com.scigraphrag.core.modules.project.repository;

import com.scigraphrag.core.modules.project.entity.ProjectOwnershipTransferEntity;
import com.scigraphrag.core.modules.project.enums.OwnershipTransferStatus;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ProjectOwnershipTransferJpaRepository
        extends JpaRepository<ProjectOwnershipTransferEntity, UUID> {
    Optional<ProjectOwnershipTransferEntity> findByProjectIdAndStatus(
            UUID projectId, OwnershipTransferStatus status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select transfer from ProjectOwnershipTransferEntity transfer where transfer.id = :id")
    Optional<ProjectOwnershipTransferEntity> findByIdForUpdate(@Param("id") UUID id);
}
