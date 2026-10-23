package com.scigraphrag.core.modules.project.service;

import com.scigraphrag.core.modules.authorization.enums.PermissionEffect;
import com.scigraphrag.core.modules.project.enums.InvitationStatus;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface InvitationService {
    InvitationPage list(UUID actorUserId, UUID projectId, int page, int size);

    IssuedInvitation create(
            UUID actorUserId, UUID projectId, String idempotencyKey, InvitationDraft draft);

    InvitationView withdraw(UUID actorUserId, UUID projectId, UUID invitationId);

    ProjectService.MembershipView accept(UUID actorUserId, String rawToken);

    void reject(UUID actorUserId, String rawToken);

    record OverrideDraft(String permissionCode, PermissionEffect effect, String reason) {}

    record InvitationDraft(
            String email, ProjectRole role, List<OverrideDraft> permissionOverrides) {}

    record InvitationView(
            UUID id,
            UUID projectId,
            String email,
            ProjectRole role,
            InvitationStatus status,
            List<OverrideDraft> requestedPermissionOverrides,
            Instant expiresAt,
            Instant createdAt) {}

    record IssuedInvitation(InvitationView invitation, String rawToken) {}

    record InvitationPage(List<InvitationView> items, ProjectService.PageView page) {}
}
