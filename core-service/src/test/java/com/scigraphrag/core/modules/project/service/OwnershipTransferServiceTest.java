package com.scigraphrag.core.modules.project.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.authorization.enums.ProjectPermissionCode;
import com.scigraphrag.core.modules.authorization.service.ProjectPermissionService;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import com.scigraphrag.core.modules.project.entity.*;
import com.scigraphrag.core.modules.project.enums.*;
import com.scigraphrag.core.modules.project.repository.*;
import com.scigraphrag.core.modules.project.service.impl.OwnershipTransferServiceImpl;
import java.time.*;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OwnershipTransferServiceTest {
    private final Instant now = Instant.parse("2026-11-09T00:00:00Z");
    private final UUID projectId = UUID.randomUUID();
    private final UUID ownerUserId = UUID.randomUUID();
    private final UUID targetUserId = UUID.randomUUID();
    private final ProjectOwnershipTransferJpaRepository transfers =
            mock(ProjectOwnershipTransferJpaRepository.class);
    private final ProjectMemberJpaRepository members = mock(ProjectMemberJpaRepository.class);
    private final ProjectJpaRepository projects = mock(ProjectJpaRepository.class);
    private final IdentityDirectoryService identities = mock(IdentityDirectoryService.class);
    private final ProjectPermissionService permissions = mock(ProjectPermissionService.class);
    private final AuditService audit = mock(AuditService.class);
    private OwnershipTransferService service;
    private ProjectMemberEntity owner;
    private ProjectMemberEntity target;

    @BeforeEach
    void setUp() {
        owner =
                ProjectMemberEntity.create(
                        UUID.randomUUID(), projectId, ownerUserId, ProjectRole.OWNER, now);
        target =
                ProjectMemberEntity.create(
                        UUID.randomUUID(), projectId, targetUserId, ProjectRole.CURATOR, now);
        service =
                new OwnershipTransferServiceImpl(
                        transfers,
                        members,
                        projects,
                        identities,
                        permissions,
                        audit,
                        Clock.fixed(now, ZoneOffset.UTC));
        when(projects.findForUpdate(projectId))
                .thenReturn(
                        Optional.of(
                                ProjectEntity.create(
                                        projectId, "Project", null, ownerUserId, now)));
        when(identities.isActive(ownerUserId)).thenReturn(true);
        when(identities.isActive(targetUserId)).thenReturn(true);
        when(members.findActiveByProjectIdAndUserIdForUpdate(projectId, ownerUserId))
                .thenReturn(Optional.of(owner));
        when(members.findByIdAndProjectIdForUpdate(target.getId(), projectId))
                .thenReturn(Optional.of(target));
        when(members.findByIdAndProjectIdForUpdate(owner.getId(), projectId))
                .thenReturn(Optional.of(owner));
        when(permissions.allows(
                        owner.getId(), ProjectRole.OWNER, ProjectPermissionCode.OWNERSHIP_TRANSFER))
                .thenReturn(true);
        when(transfers.save(any())).thenAnswer(call -> call.getArgument(0));
    }

    @Test
    void recipientAcceptsAtomicallyAndRetryIsIdempotent() {
        OwnershipTransferService.TransferView created =
                service.create(ownerUserId, projectId, target.getId());
        ProjectOwnershipTransferEntity entity =
                ProjectOwnershipTransferEntity.create(
                        created.id(), projectId, owner.getId(), target.getId(), now);
        when(transfers.findByIdForUpdate(created.id())).thenReturn(Optional.of(entity));

        OwnershipTransferService.TransferView accepted = service.accept(targetUserId, created.id());

        assertThat(accepted.status()).isEqualTo(OwnershipTransferStatus.ACCEPTED);
        assertThat(owner.getRole()).isEqualTo(ProjectRole.RESEARCHER);
        assertThat(target.getRole()).isEqualTo(ProjectRole.OWNER);
        verify(members).saveAndFlush(owner);
        verify(members).saveAndFlush(target);
        verify(permissions).clearOverrides(owner.getId());
        verify(permissions).clearOverrides(target.getId());
        verify(transfers).saveAndFlush(entity);
        assertThat(service.accept(targetUserId, created.id()).status())
                .isEqualTo(OwnershipTransferStatus.ACCEPTED);
    }

    @Test
    void recipientDeclinesWithoutChangingRolesAndRetryIsIdempotent() {
        ProjectOwnershipTransferEntity entity =
                ProjectOwnershipTransferEntity.create(
                        UUID.randomUUID(), projectId, owner.getId(), target.getId(), now);
        when(transfers.findByIdForUpdate(entity.getId())).thenReturn(Optional.of(entity));

        OwnershipTransferService.TransferView declined =
                service.decline(targetUserId, entity.getId());

        assertThat(declined.status()).isEqualTo(OwnershipTransferStatus.DECLINED);
        assertThat(owner.getRole()).isEqualTo(ProjectRole.OWNER);
        assertThat(target.getRole()).isEqualTo(ProjectRole.CURATOR);
        verify(transfers).saveAndFlush(entity);
        assertThat(service.decline(targetUserId, entity.getId()).status())
                .isEqualTo(OwnershipTransferStatus.DECLINED);
    }

    @Test
    void currentOwnerCancelsWithoutChangingRolesAndRetryIsIdempotent() {
        ProjectOwnershipTransferEntity entity =
                ProjectOwnershipTransferEntity.create(
                        UUID.randomUUID(), projectId, owner.getId(), target.getId(), now);
        when(transfers.findByIdForUpdate(entity.getId())).thenReturn(Optional.of(entity));

        OwnershipTransferService.TransferView cancelled =
                service.cancel(ownerUserId, entity.getId());

        assertThat(cancelled.status()).isEqualTo(OwnershipTransferStatus.CANCELLED);
        assertThat(owner.getRole()).isEqualTo(ProjectRole.OWNER);
        assertThat(target.getRole()).isEqualTo(ProjectRole.CURATOR);
        verify(transfers).saveAndFlush(entity);
        assertThat(service.cancel(ownerUserId, entity.getId()).status())
                .isEqualTo(OwnershipTransferStatus.CANCELLED);
    }

    @Test
    void preventsOwnerFromDecliningAndRecipientFromCancelling() {
        ProjectOwnershipTransferEntity entity =
                ProjectOwnershipTransferEntity.create(
                        UUID.randomUUID(), projectId, owner.getId(), target.getId(), now);
        when(transfers.findByIdForUpdate(entity.getId())).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.decline(ownerUserId, entity.getId()))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("target member");
        assertThatThrownBy(() -> service.cancel(targetUserId, entity.getId()))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("current Project Owner");
    }

    @Test
    void exposesPendingTransferOnlyToCurrentOwnerOrTarget() {
        ProjectOwnershipTransferEntity pending =
                ProjectOwnershipTransferEntity.create(
                        UUID.randomUUID(), projectId, owner.getId(), target.getId(), now);
        when(transfers.findByProjectIdAndStatus(
                        projectId, OwnershipTransferStatus.PENDING_ACCEPTANCE))
                .thenReturn(Optional.of(pending));
        when(members.findByProjectIdAndUserIdAndStatus(projectId, ownerUserId, MemberStatus.ACTIVE))
                .thenReturn(Optional.of(owner));
        when(members.findByProjectIdAndUserIdAndStatus(
                        projectId, targetUserId, MemberStatus.ACTIVE))
                .thenReturn(Optional.of(target));

        assertThat(service.pending(ownerUserId, projectId).id()).isEqualTo(pending.getId());
        assertThat(service.pending(targetUserId, projectId).id()).isEqualTo(pending.getId());

        UUID otherUserId = UUID.randomUUID();
        ProjectMemberEntity other =
                ProjectMemberEntity.create(
                        UUID.randomUUID(), projectId, otherUserId, ProjectRole.RESEARCHER, now);
        when(identities.isActive(otherUserId)).thenReturn(true);
        when(members.findByProjectIdAndUserIdAndStatus(projectId, otherUserId, MemberStatus.ACTIVE))
                .thenReturn(Optional.of(other));
        assertThat(service.pending(otherUserId, projectId)).isNull();
    }

    @Test
    void deniesWrongRecipientAndStaleOwnerWithoutPartialRoleChange() {
        ProjectOwnershipTransferEntity entity =
                ProjectOwnershipTransferEntity.create(
                        UUID.randomUUID(), projectId, owner.getId(), target.getId(), now);
        when(transfers.findByIdForUpdate(entity.getId())).thenReturn(Optional.of(entity));
        UUID attacker = UUID.randomUUID();
        when(identities.isActive(attacker)).thenReturn(true);

        assertThatThrownBy(() -> service.accept(attacker, entity.getId()))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("target member");

        owner.changeRole(ProjectRole.RESEARCHER);
        assertThatThrownBy(() -> service.accept(targetUserId, entity.getId()))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("ownership has changed");
        assertThat(target.getRole()).isEqualTo(ProjectRole.CURATOR);
    }

    @Test
    void duplicateCreateReturnsSameTargetButRejectsDifferentTarget() {
        ProjectOwnershipTransferEntity pending =
                ProjectOwnershipTransferEntity.create(
                        UUID.randomUUID(), projectId, owner.getId(), target.getId(), now);
        when(transfers.findByProjectIdAndStatus(
                        projectId, OwnershipTransferStatus.PENDING_ACCEPTANCE))
                .thenReturn(Optional.of(pending));

        assertThat(service.create(ownerUserId, projectId, target.getId()).id())
                .isEqualTo(pending.getId());

        ProjectMemberEntity another =
                ProjectMemberEntity.create(
                        UUID.randomUUID(),
                        projectId,
                        UUID.randomUUID(),
                        ProjectRole.RESEARCHER,
                        now);
        when(members.findByIdAndProjectIdForUpdate(another.getId(), projectId))
                .thenReturn(Optional.of(another));
        assertThatThrownBy(() -> service.create(ownerUserId, projectId, another.getId()))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("already pending");
    }

    @Test
    void deniesInactiveNonOwnerOrUnderprivilegedInitiator() {
        when(identities.isActive(ownerUserId)).thenReturn(false);
        assertThatThrownBy(() -> service.create(ownerUserId, projectId, target.getId()))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("Active account");

        when(identities.isActive(ownerUserId)).thenReturn(true);
        owner.changeRole(ProjectRole.RESEARCHER);
        assertThatThrownBy(() -> service.create(ownerUserId, projectId, target.getId()))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("Owner permission");

        owner.changeRole(ProjectRole.OWNER);
        when(permissions.allows(
                        owner.getId(), ProjectRole.OWNER, ProjectPermissionCode.OWNERSHIP_TRANSFER))
                .thenReturn(false);
        assertThatThrownBy(() -> service.create(ownerUserId, projectId, target.getId()))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("Owner permission");
    }

    @Test
    void deniesIneligibleTargetAndLockedProject() {
        target.remove(now);
        assertThatThrownBy(() -> service.create(ownerUserId, projectId, target.getId()))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("active non-owner");

        ProjectEntity archived = ProjectEntity.create(projectId, "Project", null, ownerUserId, now);
        archived.updateSettings(null, null, UUID.randomUUID(), true, now);
        archived.activate(now);
        archived.archive(now);
        when(projects.findForUpdate(projectId)).thenReturn(Optional.of(archived));
        assertThatThrownBy(() -> service.create(ownerUserId, projectId, target.getId()))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("does not allow ownership transfer");
    }
}
