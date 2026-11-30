package com.scigraphrag.core.modules.project.service.impl;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.authorization.enums.ProjectPermissionCode;
import com.scigraphrag.core.modules.authorization.service.ProjectPermissionService;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import com.scigraphrag.core.modules.project.entity.ProjectMemberEntity;
import com.scigraphrag.core.modules.project.enums.MemberStatus;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import com.scigraphrag.core.modules.project.enums.ProjectStatus;
import com.scigraphrag.core.modules.project.repository.ProjectJpaRepository;
import com.scigraphrag.core.modules.project.repository.ProjectMemberJpaRepository;
import com.scigraphrag.core.modules.project.service.MemberService;
import com.scigraphrag.core.modules.project.service.ProjectService;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class MemberServiceImpl implements MemberService {
    private static final int MAX_PAGE_SIZE = 100;

    private final ProjectMemberJpaRepository members;
    private final ProjectJpaRepository projects;
    private final IdentityDirectoryService identities;
    private final ProjectPermissionService permissions;
    private final AuditService audit;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public MemberPage list(UUID actorUserId, UUID projectId, int page, int size) {
        requirePermission(actorUserId, projectId, ProjectPermissionCode.PROJECT_VIEW);
        Page<ProjectMemberEntity> result =
                members.findAllByProjectIdAndStatus(
                        projectId,
                        MemberStatus.ACTIVE,
                        PageRequest.of(
                                page,
                                Math.min(Math.max(size, 1), MAX_PAGE_SIZE),
                                Sort.by(Sort.Direction.ASC, "joinedAt")));
        return new MemberPage(
                result.getContent().stream().map(this::view).toList(),
                new ProjectService.PageView(
                        result.getNumber(),
                        result.getSize(),
                        result.getTotalElements(),
                        result.getTotalPages(),
                        result.isFirst(),
                        result.isLast()));
    }

    @Override
    @Transactional(readOnly = true)
    public List<ProjectPermissionService.PermissionDefinitionView> permissionCatalog(
            UUID actorUserId, UUID projectId) {
        requirePermission(actorUserId, projectId, ProjectPermissionCode.PROJECT_VIEW);
        return permissions.catalog();
    }

    @Override
    @Transactional
    public MemberView changeRole(
            UUID actorUserId, UUID projectId, UUID memberId, ProjectRole newRole) {
        ProjectMemberEntity owner = requireOwner(actorUserId, projectId, false);
        ProjectMemberEntity target = requireMutableMember(projectId, memberId);
        requireInvitableRole(newRole);
        if (target.getRole() == newRole) return view(target);
        target.changeRole(newRole);
        audit.record(
                actorUserId,
                owner.getId(),
                projectId,
                "PROJECT_MEMBER_ROLE_CHANGED",
                "PROJECT_MEMBER",
                memberId,
                null);
        return view(target);
    }

    @Override
    @Transactional
    public MemberView replaceOverrides(
            UUID actorUserId,
            UUID projectId,
            UUID memberId,
            List<ProjectPermissionService.OverrideDraft> requested) {
        ProjectMemberEntity owner = requireOwner(actorUserId, projectId, false);
        ProjectMemberEntity target = requireMutableMember(projectId, memberId);
        Instant now = clock.instant();
        permissions.replaceOverrides(target.getId(), owner.getId(), requested, now);
        audit.record(
                actorUserId,
                owner.getId(),
                projectId,
                "PROJECT_MEMBER_PERMISSION_OVERRIDES_REPLACED",
                "PROJECT_MEMBER",
                memberId,
                null);
        return view(target);
    }

    @Override
    @Transactional
    public void remove(UUID actorUserId, UUID projectId, UUID memberId) {
        ProjectMemberEntity owner = requireOwner(actorUserId, projectId, true);
        ProjectMemberEntity target = requireMutableMember(projectId, memberId);
        permissions.clearOverrides(target.getId());
        target.remove(clock.instant());
        members.saveAndFlush(target);
        audit.record(
                actorUserId,
                owner.getId(),
                projectId,
                "PROJECT_MEMBER_REMOVED",
                "PROJECT_MEMBER",
                memberId,
                null);
    }

    @Override
    @Transactional
    public void leave(UUID actorUserId, UUID projectId) {
        requireMembershipProjectForUpdate(projectId, true);
        if (!identities.isActive(actorUserId)) {
            throw forbidden("Active account is required");
        }
        ProjectMemberEntity member =
                members.findActiveByProjectIdAndUserIdForUpdate(projectId, actorUserId)
                        .orElseThrow(() -> forbidden("Active Project membership is required"));
        if (member.getRole() == ProjectRole.OWNER) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.OWNER_TRANSFER_REQUIRED,
                    "Project Owner must transfer ownership before leaving");
        }
        permissions.clearOverrides(member.getId());
        member.leave(clock.instant());
        members.saveAndFlush(member);
        audit.record(
                actorUserId,
                member.getId(),
                projectId,
                "PROJECT_MEMBER_LEFT",
                "PROJECT_MEMBER",
                member.getId(),
                null);
    }

    private ProjectMemberEntity requireOwner(
            UUID actorUserId, UUID projectId, boolean allowArchived) {
        requireMembershipProjectForUpdate(projectId, allowArchived);
        if (!identities.isActive(actorUserId)) throw forbidden("Active account is required");
        ProjectMemberEntity member = requireActiveMembership(actorUserId, projectId);
        if (member.getRole() != ProjectRole.OWNER
                || !permissions.allows(
                        member.getId(), member.getRole(), ProjectPermissionCode.MEMBER_MANAGE)) {
            throw forbidden("Project Owner permission is required");
        }
        return member;
    }

    private ProjectMemberEntity requirePermission(
            UUID actorUserId, UUID projectId, ProjectPermissionCode permissionCode) {
        if (!identities.isActive(actorUserId)) throw forbidden("Active account is required");
        if (projects.findById(projectId)
                .filter(project -> project.getStatus() != ProjectStatus.RECYCLE_BIN)
                .filter(project -> project.getStatus() != ProjectStatus.PURGED)
                .isEmpty()) {
            throw notFound("Project was not found");
        }
        ProjectMemberEntity member = requireActiveMembership(actorUserId, projectId);
        if (!permissions.allows(member.getId(), member.getRole(), permissionCode)) {
            throw forbidden("Required Project permission is missing");
        }
        return member;
    }

    private ProjectMemberEntity requireActiveMembership(UUID actorUserId, UUID projectId) {
        return members.findByProjectIdAndUserIdAndStatus(
                        projectId, actorUserId, MemberStatus.ACTIVE)
                .orElseThrow(() -> forbidden("Active Project membership is required"));
    }

    private ProjectMemberEntity requireMutableMember(UUID projectId, UUID memberId) {
        ProjectMemberEntity target =
                members.findByIdAndProjectIdForUpdate(memberId, projectId)
                        .orElseThrow(() -> notFound("Project member was not found"));
        if (target.getRole() == ProjectRole.OWNER) {
            throw invalidState("Project Owner membership cannot be changed in MVP");
        }
        if (target.getStatus() != MemberStatus.ACTIVE) {
            throw invalidState("Only an active Project member can be changed");
        }
        return target;
    }

    private void requireMembershipProjectForUpdate(UUID projectId, boolean allowArchived) {
        if (projects.findForUpdate(projectId)
                .filter(
                        project ->
                                project.getStatus() == ProjectStatus.DRAFT
                                        || project.getStatus() == ProjectStatus.ACTIVE
                                        || (allowArchived
                                                && project.getStatus() == ProjectStatus.ARCHIVED))
                .isEmpty()) {
            throw membershipLocked("Project does not allow this membership operation");
        }
    }

    private void requireInvitableRole(ProjectRole role) {
        if (role != ProjectRole.RESEARCHER && role != ProjectRole.CURATOR) {
            throw invalidState("Project member role must be RESEARCHER or CURATOR");
        }
    }

    private MemberView view(ProjectMemberEntity member) {
        IdentityDirectoryService.UserAccount account =
                identities.findById(member.getUserId()).orElse(null);
        return new MemberView(
                member.getId(),
                member.getProjectId(),
                member.getUserId(),
                account == null ? null : account.displayName(),
                account == null ? null : account.normalizedEmail(),
                member.getRole(),
                member.getStatus(),
                permissions.resolve(member.getId(), member.getRole()),
                permissions.overrides(member.getId()),
                member.getJoinedAt(),
                member.getRemovedAt());
    }

    private ApiException forbidden(String message) {
        return new ApiException(HttpStatus.FORBIDDEN, ErrorCode.PERMISSION_DENIED, message);
    }

    private ApiException notFound(String message) {
        return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.RESOURCE_NOT_FOUND, message);
    }

    private ApiException invalidState(String message) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.INVALID_STATE_TRANSITION, message);
    }

    private ApiException membershipLocked(String message) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.PROJECT_MEMBERSHIP_LOCKED, message);
    }
}
