package com.scigraphrag.core.modules.project.repository;

import com.scigraphrag.core.modules.project.entity.ProjectMemberEntity;
import com.scigraphrag.core.modules.project.enums.MemberStatus;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ProjectMemberJpaRepository extends JpaRepository<ProjectMemberEntity, UUID> {
    Optional<ProjectMemberEntity> findByProjectIdAndUserIdAndStatus(
            UUID projectId, UUID userId, MemberStatus status);

    Page<ProjectMemberEntity> findAllByProjectIdAndStatus(
            UUID projectId, MemberStatus status, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
            "select member from ProjectMemberEntity member where member.id = :memberId and member.projectId = :projectId")
    Optional<ProjectMemberEntity> findByIdAndProjectIdForUpdate(
            @Param("memberId") UUID memberId, @Param("projectId") UUID projectId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
            "select member from ProjectMemberEntity member where member.projectId = :projectId and member.userId = :userId and member.status = com.scigraphrag.core.modules.project.enums.MemberStatus.ACTIVE")
    Optional<ProjectMemberEntity> findActiveByProjectIdAndUserIdForUpdate(
            @Param("projectId") UUID projectId, @Param("userId") UUID userId);

    List<ProjectMemberEntity> findAllByUserIdAndStatus(UUID userId, MemberStatus status);

    Optional<ProjectMemberEntity> findByProjectIdAndRoleAndStatus(
            UUID projectId, ProjectRole role, MemberStatus status);

    Optional<ProjectMemberEntity> findByInvitationId(UUID invitationId);
}
