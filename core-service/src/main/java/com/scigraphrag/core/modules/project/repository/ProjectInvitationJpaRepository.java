package com.scigraphrag.core.modules.project.repository;

import com.scigraphrag.core.modules.project.entity.ProjectInvitationEntity;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ProjectInvitationJpaRepository
        extends JpaRepository<ProjectInvitationEntity, UUID> {
    Page<ProjectInvitationEntity> findAllByProjectId(UUID projectId, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
            "select invitation from ProjectInvitationEntity invitation where invitation.id = :id and invitation.projectId = :projectId")
    Optional<ProjectInvitationEntity> findByIdAndProjectIdForUpdate(
            @Param("id") UUID id, @Param("projectId") UUID projectId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
            "select invitation from ProjectInvitationEntity invitation where invitation.projectId = :projectId and lower(invitation.inviteeEmailSnapshot) = lower(:email) and invitation.status = com.scigraphrag.core.modules.project.enums.InvitationStatus.PENDING")
    Optional<ProjectInvitationEntity> findPendingByProjectIdAndEmailForUpdate(
            @Param("projectId") UUID projectId, @Param("email") String email);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
            "select invitation from ProjectInvitationEntity invitation where invitation.invitationTokenHash = :tokenHash")
    Optional<ProjectInvitationEntity> findByTokenHashForUpdate(
            @Param("tokenHash") String tokenHash);

    @Query(
            "select invitation from ProjectInvitationEntity invitation where invitation.invitationTokenHash = :tokenHash")
    Optional<ProjectInvitationEntity> findByTokenHash(@Param("tokenHash") String tokenHash);

    @Modifying
    @Query(
            "update ProjectInvitationEntity invitation set invitation.status = com.scigraphrag.core.modules.project.enums.InvitationStatus.EXPIRED where invitation.projectId = :projectId and lower(invitation.inviteeEmailSnapshot) = lower(:email) and invitation.status = com.scigraphrag.core.modules.project.enums.InvitationStatus.PENDING and invitation.expiresAt <= :now")
    int expirePending(
            @Param("projectId") UUID projectId,
            @Param("email") String email,
            @Param("now") Instant now);
}
