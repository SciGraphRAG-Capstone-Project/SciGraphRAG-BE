package com.scigraphrag.core.modules.project.service.impl;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.authorization.enums.ProjectPermissionCode;
import com.scigraphrag.core.modules.authorization.service.ProjectPermissionService;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import com.scigraphrag.core.modules.project.entity.ProjectMemberEntity;
import com.scigraphrag.core.modules.project.entity.ProjectOwnershipTransferEntity;
import com.scigraphrag.core.modules.project.enums.*;
import com.scigraphrag.core.modules.project.repository.ProjectJpaRepository;
import com.scigraphrag.core.modules.project.repository.ProjectMemberJpaRepository;
import com.scigraphrag.core.modules.project.repository.ProjectOwnershipTransferJpaRepository;
import com.scigraphrag.core.modules.project.service.OwnershipTransferService;
import java.time.Clock;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class OwnershipTransferServiceImpl implements OwnershipTransferService {
    private final ProjectOwnershipTransferJpaRepository transfers;
    private final ProjectMemberJpaRepository members;
    private final ProjectJpaRepository projects;
    private final IdentityDirectoryService identities;
    private final ProjectPermissionService permissions;
    private final AuditService audit;
    private final Clock clock;

    @Override
    @Transactional
    public TransferView create(UUID actorUserId, UUID projectId, UUID targetMemberId) {
        lockTransferableProject(projectId);
        requireActiveAccount(actorUserId);
        ProjectMemberEntity owner = requireActiveMember(projectId, actorUserId);
        if (owner.getRole() != ProjectRole.OWNER
                || !permissions.allows(
                        owner.getId(), owner.getRole(), ProjectPermissionCode.OWNERSHIP_TRANSFER)) {
            throw forbidden("Project Owner permission is required");
        }
        ProjectMemberEntity target =
                members.findByIdAndProjectIdForUpdate(targetMemberId, projectId)
                        .filter(value -> value.getStatus() == MemberStatus.ACTIVE)
                        .filter(value -> value.getRole() != ProjectRole.OWNER)
                        .orElseThrow(
                                () -> invalidTransfer("Target must be an active non-owner member"));
        ProjectOwnershipTransferEntity existing =
                transfers
                        .findByProjectIdAndStatus(
                                projectId, OwnershipTransferStatus.PENDING_ACCEPTANCE)
                        .orElse(null);
        if (existing != null) {
            if (existing.getCurrentOwnerMemberId().equals(owner.getId())
                    && existing.getTargetMemberId().equals(target.getId())) {
                return view(existing);
            }
            throw invalidTransfer("Another ownership transfer is already pending");
        }
        ProjectOwnershipTransferEntity transfer =
                transfers.save(
                        ProjectOwnershipTransferEntity.create(
                                UUID.randomUUID(),
                                projectId,
                                owner.getId(),
                                target.getId(),
                                clock.instant()));
        audit.record(
                actorUserId,
                owner.getId(),
                projectId,
                "PROJECT_OWNERSHIP_TRANSFER_CREATED",
                "PROJECT_OWNERSHIP_TRANSFER",
                transfer.getId(),
                null);
        return view(transfer);
    }

    @Override
    @Transactional(readOnly = true)
    public TransferView pending(UUID actorUserId, UUID projectId) {
        requireActiveAccount(actorUserId);
        ProjectMemberEntity member =
                members.findByProjectIdAndUserIdAndStatus(
                                projectId, actorUserId, MemberStatus.ACTIVE)
                        .orElseThrow(() -> forbidden("Active Project membership is required"));
        ProjectOwnershipTransferEntity transfer =
                transfers
                        .findByProjectIdAndStatus(
                                projectId, OwnershipTransferStatus.PENDING_ACCEPTANCE)
                        .orElse(null);
        if (transfer == null
                || (!transfer.getCurrentOwnerMemberId().equals(member.getId())
                        && !transfer.getTargetMemberId().equals(member.getId()))) {
            return null;
        }
        return view(transfer);
    }

    @Override
    @Transactional
    public TransferView accept(UUID actorUserId, UUID transferId) {
        requireActiveAccount(actorUserId);
        ProjectOwnershipTransferEntity transfer =
                transfers
                        .findByIdForUpdate(transferId)
                        .orElseThrow(() -> notFound("Ownership transfer was not found"));
        projects.findForUpdate(transfer.getProjectId())
                .filter(
                        project ->
                                project.getStatus() == ProjectStatus.DRAFT
                                        || project.getStatus() == ProjectStatus.ACTIVE)
                .orElseThrow(() -> membershipLocked("Project does not allow ownership transfer"));
        ProjectMemberEntity target =
                members.findByIdAndProjectIdForUpdate(
                                transfer.getTargetMemberId(), transfer.getProjectId())
                        .orElseThrow(() -> invalidTransfer("Target membership is unavailable"));
        if (!target.getUserId().equals(actorUserId)) {
            throw forbidden("Only the target member can accept ownership transfer");
        }
        if (transfer.getStatus() == OwnershipTransferStatus.ACCEPTED) return view(transfer);
        if (target.getStatus() != MemberStatus.ACTIVE || target.getRole() == ProjectRole.OWNER) {
            throw invalidTransfer("Target membership is no longer eligible");
        }
        ProjectMemberEntity owner =
                members.findByIdAndProjectIdForUpdate(
                                transfer.getCurrentOwnerMemberId(), transfer.getProjectId())
                        .filter(value -> value.getStatus() == MemberStatus.ACTIVE)
                        .filter(value -> value.getRole() == ProjectRole.OWNER)
                        .orElseThrow(() -> invalidTransfer("Current ownership has changed"));

        owner.changeRole(ProjectRole.RESEARCHER);
        members.saveAndFlush(owner);
        target.changeRole(ProjectRole.OWNER);
        members.saveAndFlush(target);
        permissions.clearOverrides(owner.getId());
        permissions.clearOverrides(target.getId());
        transfer.accept(clock.instant());
        transfers.saveAndFlush(transfer);
        audit.record(
                actorUserId,
                target.getId(),
                transfer.getProjectId(),
                "PROJECT_OWNERSHIP_TRANSFER_ACCEPTED",
                "PROJECT_OWNERSHIP_TRANSFER",
                transfer.getId(),
                null);
        return view(transfer);
    }

    @Override
    @Transactional
    public TransferView decline(UUID actorUserId, UUID transferId) {
        requireActiveAccount(actorUserId);
        ProjectOwnershipTransferEntity transfer = requireTransfer(transferId);
        ProjectMemberEntity target =
                members.findByIdAndProjectIdForUpdate(
                                transfer.getTargetMemberId(), transfer.getProjectId())
                        .orElseThrow(() -> invalidTransfer("Target membership is unavailable"));
        if (!target.getUserId().equals(actorUserId)) {
            throw forbidden("Only the target member can decline ownership transfer");
        }
        if (transfer.getStatus() == OwnershipTransferStatus.DECLINED) return view(transfer);
        requirePending(transfer);
        transfer.decline();
        transfers.saveAndFlush(transfer);
        audit.record(
                actorUserId,
                target.getId(),
                transfer.getProjectId(),
                "PROJECT_OWNERSHIP_TRANSFER_DECLINED",
                "PROJECT_OWNERSHIP_TRANSFER",
                transfer.getId(),
                null);
        return view(transfer);
    }

    @Override
    @Transactional
    public TransferView cancel(UUID actorUserId, UUID transferId) {
        requireActiveAccount(actorUserId);
        ProjectOwnershipTransferEntity transfer = requireTransfer(transferId);
        ProjectMemberEntity owner =
                members.findByIdAndProjectIdForUpdate(
                                transfer.getCurrentOwnerMemberId(), transfer.getProjectId())
                        .orElseThrow(
                                () -> invalidTransfer("Current Owner membership is unavailable"));
        if (!owner.getUserId().equals(actorUserId) || owner.getRole() != ProjectRole.OWNER) {
            throw forbidden("Only the current Project Owner can cancel ownership transfer");
        }
        if (transfer.getStatus() == OwnershipTransferStatus.CANCELLED) return view(transfer);
        requirePending(transfer);
        transfer.cancel();
        transfers.saveAndFlush(transfer);
        audit.record(
                actorUserId,
                owner.getId(),
                transfer.getProjectId(),
                "PROJECT_OWNERSHIP_TRANSFER_CANCELLED",
                "PROJECT_OWNERSHIP_TRANSFER",
                transfer.getId(),
                null);
        return view(transfer);
    }

    private ProjectOwnershipTransferEntity requireTransfer(UUID transferId) {
        return transfers
                .findByIdForUpdate(transferId)
                .orElseThrow(() -> notFound("Ownership transfer was not found"));
    }

    private void requirePending(ProjectOwnershipTransferEntity transfer) {
        if (transfer.getStatus() != OwnershipTransferStatus.PENDING_ACCEPTANCE) {
            throw invalidTransfer("Ownership transfer is no longer pending");
        }
    }

    private void lockTransferableProject(UUID projectId) {
        projects.findForUpdate(projectId)
                .filter(
                        project ->
                                project.getStatus() == ProjectStatus.DRAFT
                                        || project.getStatus() == ProjectStatus.ACTIVE)
                .orElseThrow(() -> membershipLocked("Project does not allow ownership transfer"));
    }

    private ProjectMemberEntity requireActiveMember(UUID projectId, UUID userId) {
        return members.findActiveByProjectIdAndUserIdForUpdate(projectId, userId)
                .orElseThrow(() -> forbidden("Active Project membership is required"));
    }

    private void requireActiveAccount(UUID userId) {
        if (!identities.isActive(userId)) throw forbidden("Active account is required");
    }

    private TransferView view(ProjectOwnershipTransferEntity transfer) {
        return new TransferView(
                transfer.getId(),
                transfer.getProjectId(),
                transfer.getCurrentOwnerMemberId(),
                transfer.getTargetMemberId(),
                transfer.getStatus(),
                transfer.getCreatedAt(),
                transfer.getAcceptedAt());
    }

    private ApiException forbidden(String message) {
        return new ApiException(HttpStatus.FORBIDDEN, ErrorCode.PERMISSION_DENIED, message);
    }

    private ApiException notFound(String message) {
        return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.RESOURCE_NOT_FOUND, message);
    }

    private ApiException invalidTransfer(String message) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.OWNERSHIP_TRANSFER_INVALID, message);
    }

    private ApiException membershipLocked(String message) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.PROJECT_MEMBERSHIP_LOCKED, message);
    }
}
