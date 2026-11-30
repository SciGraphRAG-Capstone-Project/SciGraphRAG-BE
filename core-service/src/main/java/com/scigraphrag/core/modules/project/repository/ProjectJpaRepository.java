package com.scigraphrag.core.modules.project.repository;

import com.scigraphrag.core.modules.project.entity.ProjectEntity;
import com.scigraphrag.core.modules.project.enums.ProjectStatus;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ProjectJpaRepository extends JpaRepository<ProjectEntity, UUID> {
    Page<ProjectEntity> findAllByIdIn(Collection<UUID> ids, Pageable pageable);

    Page<ProjectEntity> findAllByIdInAndStatusIn(
            Collection<UUID> ids, Collection<ProjectStatus> statuses, Pageable pageable);

    Page<ProjectEntity> findAllByIdInAndStatus(
            Collection<UUID> ids, ProjectStatus status, Pageable pageable);

    Optional<ProjectEntity> findByIdAndStatus(UUID id, ProjectStatus status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select project from ProjectEntity project where project.id = :id")
    Optional<ProjectEntity> findForUpdate(@Param("id") UUID id);

    @Query(
            "select project.id from ProjectEntity project where project.status = :status and project.purgeAfter <= :now order by project.purgeAfter, project.id")
    List<UUID> findExpiredRecycleBinIds(
            @Param("status") ProjectStatus status, @Param("now") Instant now, Pageable pageable);
}
