package com.scigraphrag.core.modules.project.service.impl;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.authorization.service.ProjectPermissionService;
import com.scigraphrag.core.modules.authorization.service.SystemAuthorizationService;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import com.scigraphrag.core.modules.project.entity.OwnershipRecoveryCaseEntity;
import com.scigraphrag.core.modules.project.entity.ProjectMemberEntity;
import com.scigraphrag.core.modules.project.enums.*;
import com.scigraphrag.core.modules.project.repository.OwnershipRecoveryCaseJpaRepository;
import com.scigraphrag.core.modules.project.repository.ProjectJpaRepository;
import com.scigraphrag.core.modules.project.repository.ProjectMemberJpaRepository;
import com.scigraphrag.core.modules.project.service.OwnershipRecoveryService;
import java.time.Clock;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class OwnershipRecoveryServiceImpl implements OwnershipRecoveryService {
    private final OwnershipRecoveryCaseJpaRepository recoveryCases;
    private final ProjectMemberJpaRepository members;
    private final ProjectJpaRepository projects;
    private final IdentityDirectoryService identities;
    private final SystemAuthorizationService systemAuthorization;
    private final ProjectPermissionService permissions;
    private final AuditService audit;
    private final Clock clock;

    @Override
    @Transactional
    public RecoveryView request(UUID requesterUserId, UUID projectId, String evidenceReference) {
        lockRecoverableProject(projectId);
        if (!identities.isActive(requesterUserId)) throw forbidden("Active account is required");
        ProjectMemberEntity requester =
                members.findActiveByProjectIdAndUserIdForUpdate(projectId, requesterUserId)
                        .filter(value -> value.getRole() != ProjectRole.OWNER)
                        .orElseThrow(
                                () -> forbidden("Active non-owner Project membership is required"));
        ProjectMemberEntity owner = requireOwner(projectId);
        if (identities.isActive(owner.getUserId())) {
            throw invalidRecovery("Current Project Owner is still active");
        }
        String evidence = evidenceReference == null ? "" : evidenceReference.trim();
        if (evidence.isEmpty() || evidence.length() > 500) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    ErrorCode.VALIDATION_ERROR,
                    "Recovery evidence reference must contain 1 to 500 characters");
        }
        OwnershipRecoveryCaseEntity existing =
                recoveryCases.findOpenByProjectIdForUpdate(projectId).orElse(null);
        if (existing != null) {
            existing.expireIfNeeded(clock.instant());
            if ((existing.getStatus() == OwnershipRecoveryStatus.REQUESTED
                            || existing.getStatus() == OwnershipRecoveryStatus.APPROVED)
                    && existing.getRequestedByMemberId().equals(requester.getId())
                    && existing.getEvidenceReference().equals(evidence)) {
                return view(existing);
            }
            if (existing.getStatus() == OwnershipRecoveryStatus.REQUESTED
                    || existing.getStatus() == OwnershipRecoveryStatus.APPROVED) {
                throw invalidRecovery("Another ownership recovery case is already open");
            }
        }
        OwnershipRecoveryCaseEntity recovery =
                recoveryCases.save(
                        OwnershipRecoveryCaseEntity.create(
                                UUID.randomUUID(),
                                projectId,
                                owner.getId(),
                                requester.getId(),
                                evidence,
                                clock.instant()));
        audit.record(
                requesterUserId,
                requester.getId(),
                projectId,
                "OWNERSHIP_RECOVERY_REQUESTED",
                "OWNERSHIP_RECOVERY_CASE",
                recovery.getId(),
                evidence);
        return view(recovery);
    }

    @Override
    @Transactional
    public RecoveryView approve(UUID administratorUserId, UUID recoveryCaseId) {
        systemAuthorization.requireAdministrator(administratorUserId);
        OwnershipRecoveryCaseEntity recovery = requireOpenCase(recoveryCaseId);
        if (recovery.getStatus() != OwnershipRecoveryStatus.REQUESTED) {
            throw invalidRecovery("Recovery case is not awaiting approval");
        }
        recovery.approve(administratorUserId, clock.instant());
        audit.record(
                administratorUserId,
                null,
                recovery.getProjectId(),
                "OWNERSHIP_RECOVERY_APPROVED",
                "OWNERSHIP_RECOVERY_CASE",
                recovery.getId(),
                null);
        return view(recovery);
    }

    @Override
    @Transactional
    public RecoveryView apply(UUID administratorUserId, UUID recoveryCaseId) {
        systemAuthorization.requireAdministrator(administratorUserId);
        OwnershipRecoveryCaseEntity recovery = requireOpenCase(recoveryCaseId);
        if (recovery.getStatus() == OwnershipRecoveryStatus.APPLIED) return view(recovery);
        if (recovery.getStatus() != OwnershipRecoveryStatus.APPROVED
                || administratorUserId.equals(recovery.getApprovedByAdminUserId())) {
            throw invalidRecovery("A different Administrator must apply an approved recovery");
        }
        lockRecoverableProject(recovery.getProjectId());
        ProjectMemberEntity oldOwner =
                members.findByIdAndProjectIdForUpdate(
                                recovery.getUnavailableOwnerMemberId(), recovery.getProjectId())
                        .filter(value -> value.getStatus() == MemberStatus.ACTIVE)
                        .filter(value -> value.getRole() == ProjectRole.OWNER)
                        .orElseThrow(() -> invalidRecovery("Current ownership has changed"));
        if (identities.isActive(oldOwner.getUserId())) {
            throw invalidRecovery("Current Project Owner is active again");
        }
        ProjectMemberEntity requester =
                members.findByIdAndProjectIdForUpdate(
                                recovery.getRequestedByMemberId(), recovery.getProjectId())
                        .filter(value -> value.getStatus() == MemberStatus.ACTIVE)
                        .filter(value -> value.getRole() != ProjectRole.OWNER)
                        .orElseThrow(
                                () -> invalidRecovery("Recovery requester is no longer eligible"));

        oldOwner.changeRole(ProjectRole.RESEARCHER);
        requester.changeRole(ProjectRole.OWNER);
        permissions.clearOverrides(oldOwner.getId());
        permissions.clearOverrides(requester.getId());
        recovery.apply(administratorUserId, clock.instant());
        audit.record(
                administratorUserId,
                null,
                recovery.getProjectId(),
                "OWNERSHIP_RECOVERY_APPLIED",
                "OWNERSHIP_RECOVERY_CASE",
                recovery.getId(),
                null);
        return view(recovery);
    }

    @Override
    @Transactional
    public RecoveryView cancel(UUID requesterUserId, UUID recoveryCaseId) {
        OwnershipRecoveryCaseEntity recovery = requireOpenCase(recoveryCaseId);
        ProjectMemberEntity requester =
                members.findByIdAndProjectIdForUpdate(
                                recovery.getRequestedByMemberId(), recovery.getProjectId())
                        .filter(value -> value.getUserId().equals(requesterUserId))
                        .orElseThrow(() -> forbidden("Only the requester can cancel recovery"));
        if (recovery.getStatus() != OwnershipRecoveryStatus.REQUESTED) {
            throw invalidRecovery("Only an unapproved recovery case can be cancelled");
        }
        recovery.cancel(clock.instant());
        audit.record(
                requesterUserId,
                requester.getId(),
                recovery.getProjectId(),
                "OWNERSHIP_RECOVERY_CANCELLED",
                "OWNERSHIP_RECOVERY_CASE",
                recovery.getId(),
                null);
        return view(recovery);
    }

    private OwnershipRecoveryCaseEntity requireOpenCase(UUID recoveryCaseId) {
        OwnershipRecoveryCaseEntity recovery =
                recoveryCases
                        .findByIdForUpdate(recoveryCaseId)
                        .orElseThrow(() -> notFound("Ownership recovery case was not found"));
        recovery.expireIfNeeded(clock.instant());
        if (recovery.getStatus() == OwnershipRecoveryStatus.EXPIRED) {
            throw invalidRecovery("Ownership recovery case has expired");
        }
        return recovery;
    }

    private void lockRecoverableProject(UUID projectId) {
        projects.findForUpdate(projectId)
                .filter(project -> project.getStatus() != ProjectStatus.RECYCLE_BIN)
                .filter(project -> project.getStatus() != ProjectStatus.PURGED)
                .orElseThrow(() -> membershipLocked("Project does not allow ownership recovery"));
    }

    private ProjectMemberEntity requireOwner(UUID projectId) {
        return members.findByProjectIdAndRoleAndStatus(
                        projectId, ProjectRole.OWNER, MemberStatus.ACTIVE)
                .orElseThrow(() -> invalidRecovery("Project has no active Owner"));
    }

    private RecoveryView view(OwnershipRecoveryCaseEntity recovery) {
        return new RecoveryView(
                recovery.getId(),
                recovery.getProjectId(),
                recovery.getUnavailableOwnerMemberId(),
                recovery.getRequestedByMemberId(),
                recovery.getEvidenceReference(),
                recovery.getStatus(),
                recovery.getApprovedByAdminUserId(),
                recovery.getAppliedByAdminUserId(),
                recovery.getCreatedAt(),
                recovery.getExpiresAt());
    }

    private ApiException forbidden(String message) {
        return new ApiException(HttpStatus.FORBIDDEN, ErrorCode.PERMISSION_DENIED, message);
    }

    private ApiException notFound(String message) {
        return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.RESOURCE_NOT_FOUND, message);
    }

    private ApiException invalidRecovery(String message) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.OWNERSHIP_TRANSFER_INVALID, message);
    }

    private ApiException membershipLocked(String message) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.PROJECT_MEMBERSHIP_LOCKED, message);
    }
}
