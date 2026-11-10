package com.scigraphrag.core.modules.project.service;

import com.scigraphrag.core.modules.authorization.service.ProjectPermissionService;
import com.scigraphrag.core.modules.project.enums.MemberStatus;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface MemberService {
    MemberPage list(UUID actorUserId, UUID projectId, int page, int size);

    List<ProjectPermissionService.PermissionDefinitionView> permissionCatalog(
            UUID actorUserId, UUID projectId);

    MemberView changeRole(UUID actorUserId, UUID projectId, UUID memberId, ProjectRole newRole);

    MemberView replaceOverrides(
            UUID actorUserId,
            UUID projectId,
            UUID memberId,
            List<ProjectPermissionService.OverrideDraft> overrides);

    void remove(UUID actorUserId, UUID projectId, UUID memberId);

    void leave(UUID actorUserId, UUID projectId);

    record MemberView(
            UUID id,
            UUID projectId,
            UUID userId,
            String userDisplayName,
            String userEmail,
            ProjectRole role,
            MemberStatus status,
            List<String> effectivePermissions,
            List<ProjectPermissionService.OverrideView> permissionOverrides,
            Instant joinedAt,
            Instant removedAt) {}

    record MemberPage(List<MemberView> items, ProjectService.PageView page) {}
}
