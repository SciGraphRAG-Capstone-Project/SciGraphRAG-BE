package com.scigraphrag.core.modules.project.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.authorization.service.ProjectPermissionService;
import com.scigraphrag.core.modules.authorization.service.SystemAuthorizationService;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import com.scigraphrag.core.modules.project.entity.*;
import com.scigraphrag.core.modules.project.enums.*;
import com.scigraphrag.core.modules.project.repository.*;
import com.scigraphrag.core.modules.project.service.impl.OwnershipRecoveryServiceImpl;
import java.time.*;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OwnershipRecoveryServiceTest {
    private final Instant now = Instant.parse("2026-11-09T00:00:00Z");
    private final UUID projectId = UUID.randomUUID();
    private final UUID ownerUserId = UUID.randomUUID();
    private final UUID requesterUserId = UUID.randomUUID();
    private final UUID approvingAdminId = UUID.randomUUID();
    private final UUID applyingAdminId = UUID.randomUUID();
    private final OwnershipRecoveryCaseJpaRepository cases =
            mock(OwnershipRecoveryCaseJpaRepository.class);
    private final ProjectMemberJpaRepository members = mock(ProjectMemberJpaRepository.class);
    private final ProjectJpaRepository projects = mock(ProjectJpaRepository.class);
    private final IdentityDirectoryService identities = mock(IdentityDirectoryService.class);
    private final SystemAuthorizationService systemAuthorization =
            mock(SystemAuthorizationService.class);
    private final ProjectPermissionService permissions = mock(ProjectPermissionService.class);
    private final AuditService audit = mock(AuditService.class);
    private OwnershipRecoveryService service;
    private ProjectMemberEntity owner;
    private ProjectMemberEntity requester;

    @BeforeEach
    void setUp() {
        owner =
                ProjectMemberEntity.create(
                        UUID.randomUUID(), projectId, ownerUserId, ProjectRole.OWNER, now);
        requester =
                ProjectMemberEntity.create(
                        UUID.randomUUID(), projectId, requesterUserId, ProjectRole.RESEARCHER, now);
        service =
                new OwnershipRecoveryServiceImpl(
                        cases,
                        members,
                        projects,
                        identities,
                        systemAuthorization,
                        permissions,
                        audit,
                        Clock.fixed(now, ZoneOffset.UTC));
        when(projects.findForUpdate(projectId))
                .thenReturn(
                        Optional.of(
                                ProjectEntity.create(
                                        projectId, "Project", null, ownerUserId, now)));
        when(identities.isActive(requesterUserId)).thenReturn(true);
        when(identities.isActive(ownerUserId)).thenReturn(false);
        when(members.findActiveByProjectIdAndUserIdForUpdate(projectId, requesterUserId))
                .thenReturn(Optional.of(requester));
        when(members.findByProjectIdAndRoleAndStatus(
                        projectId, ProjectRole.OWNER, MemberStatus.ACTIVE))
                .thenReturn(Optional.of(owner));
        when(members.findByIdAndProjectIdForUpdate(owner.getId(), projectId))
                .thenReturn(Optional.of(owner));
        when(members.findByIdAndProjectIdForUpdate(requester.getId(), projectId))
                .thenReturn(Optional.of(requester));
        when(cases.save(any())).thenAnswer(call -> call.getArgument(0));
    }

    @Test
    void requiresTwoDifferentAdminsAndKeepsExactlyOneOwner() {
        OwnershipRecoveryService.RecoveryView requested =
                service.request(requesterUserId, projectId, "case/evidence/123");
        OwnershipRecoveryCaseEntity entity =
                OwnershipRecoveryCaseEntity.create(
                        requested.id(),
                        projectId,
                        owner.getId(),
                        requester.getId(),
                        requested.evidenceReference(),
                        now);
        when(cases.findByIdForUpdate(entity.getId())).thenReturn(Optional.of(entity));

        service.approve(approvingAdminId, entity.getId());
        assertThatThrownBy(() -> service.apply(approvingAdminId, entity.getId()))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("different Administrator");

        OwnershipRecoveryService.RecoveryView applied =
                service.apply(applyingAdminId, entity.getId());
        assertThat(applied.status()).isEqualTo(OwnershipRecoveryStatus.APPLIED);
        assertThat(owner.getRole()).isEqualTo(ProjectRole.RESEARCHER);
        assertThat(requester.getRole()).isEqualTo(ProjectRole.OWNER);
        verify(systemAuthorization, times(2)).requireAdministrator(approvingAdminId);
        verify(systemAuthorization).requireAdministrator(applyingAdminId);
        assertThat(service.apply(applyingAdminId, entity.getId()).status())
                .isEqualTo(OwnershipRecoveryStatus.APPLIED);
    }

    @Test
    void failsClosedWhenOwnerIsActiveOrEvidenceIsMissing() {
        when(identities.isActive(ownerUserId)).thenReturn(true);
        assertThatThrownBy(() -> service.request(requesterUserId, projectId, "case/evidence/123"))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("still active");

        when(identities.isActive(ownerUserId)).thenReturn(false);
        assertThatThrownBy(() -> service.request(requesterUserId, projectId, " "))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("evidence reference");
    }

    @Test
    void requesterCanCancelOnlyBeforeApproval() {
        OwnershipRecoveryCaseEntity entity =
                OwnershipRecoveryCaseEntity.create(
                        UUID.randomUUID(),
                        projectId,
                        owner.getId(),
                        requester.getId(),
                        "case/evidence/123",
                        now);
        when(cases.findByIdForUpdate(entity.getId())).thenReturn(Optional.of(entity));

        assertThat(service.cancel(requesterUserId, entity.getId()).status())
                .isEqualTo(OwnershipRecoveryStatus.CANCELLED);
    }

    @Test
    void duplicateRequestIsIdempotentButDifferentEvidenceConflicts() {
        OwnershipRecoveryService.RecoveryView first =
                service.request(requesterUserId, projectId, "case/evidence/123");
        OwnershipRecoveryCaseEntity existing =
                OwnershipRecoveryCaseEntity.create(
                        first.id(),
                        projectId,
                        owner.getId(),
                        requester.getId(),
                        first.evidenceReference(),
                        now);
        when(cases.findOpenByProjectIdForUpdate(projectId)).thenReturn(Optional.of(existing));

        assertThat(service.request(requesterUserId, projectId, "case/evidence/123").id())
                .isEqualTo(first.id());
        assertThatThrownBy(
                        () ->
                                service.request(
                                        requesterUserId, projectId, "case/evidence/different"))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("already open");
    }

    @Test
    void deniesInactiveOrOwnerRequesterAndInvalidEvidenceLength() {
        when(identities.isActive(requesterUserId)).thenReturn(false);
        assertThatThrownBy(() -> service.request(requesterUserId, projectId, "case/evidence/123"))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("Active account");

        when(identities.isActive(requesterUserId)).thenReturn(true);
        when(members.findActiveByProjectIdAndUserIdForUpdate(projectId, requesterUserId))
                .thenReturn(Optional.of(owner));
        assertThatThrownBy(() -> service.request(requesterUserId, projectId, "case/evidence/123"))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("non-owner");

        when(members.findActiveByProjectIdAndUserIdForUpdate(projectId, requesterUserId))
                .thenReturn(Optional.of(requester));
        assertThatThrownBy(() -> service.request(requesterUserId, projectId, "x".repeat(501)))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("1 to 500");
        assertThatThrownBy(() -> service.request(requesterUserId, projectId, null))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("1 to 500");
    }

    @Test
    void rejectsExpiredApprovedOrNoLongerSafeRecoveryCases() {
        OwnershipRecoveryCaseEntity approved =
                OwnershipRecoveryCaseEntity.create(
                        UUID.randomUUID(),
                        projectId,
                        owner.getId(),
                        requester.getId(),
                        "case/evidence/123",
                        now);
        approved.approve(approvingAdminId, now);
        when(cases.findByIdForUpdate(approved.getId())).thenReturn(Optional.of(approved));
        assertThatThrownBy(() -> service.approve(applyingAdminId, approved.getId()))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("not awaiting approval");
        assertThatThrownBy(() -> service.cancel(requesterUserId, approved.getId()))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("unapproved");

        when(identities.isActive(ownerUserId)).thenReturn(true);
        assertThatThrownBy(() -> service.apply(applyingAdminId, approved.getId()))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("active again");

        OwnershipRecoveryCaseEntity expired =
                OwnershipRecoveryCaseEntity.create(
                        UUID.randomUUID(),
                        projectId,
                        owner.getId(),
                        requester.getId(),
                        "case/evidence/expired",
                        now.minus(Duration.ofDays(8)));
        when(cases.findByIdForUpdate(expired.getId())).thenReturn(Optional.of(expired));
        assertThatThrownBy(() -> service.approve(applyingAdminId, expired.getId()))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("expired");
    }

    @Test
    void deniesWrongCancellationActorAndRecycleBinProject() {
        OwnershipRecoveryCaseEntity entity =
                OwnershipRecoveryCaseEntity.create(
                        UUID.randomUUID(),
                        projectId,
                        owner.getId(),
                        requester.getId(),
                        "case/evidence/123",
                        now);
        when(cases.findByIdForUpdate(entity.getId())).thenReturn(Optional.of(entity));
        assertThatThrownBy(() -> service.cancel(UUID.randomUUID(), entity.getId()))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("requester");

        ProjectEntity recycled = ProjectEntity.create(projectId, "Project", null, ownerUserId, now);
        recycled.moveToRecycleBin(now);
        when(projects.findForUpdate(projectId)).thenReturn(Optional.of(recycled));
        assertThatThrownBy(() -> service.request(requesterUserId, projectId, "case/evidence/123"))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("does not allow ownership recovery");
    }
}
