package com.scigraphrag.core.modules.project.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.authorization.enums.PermissionEffect;
import com.scigraphrag.core.modules.authorization.enums.ProjectPermissionCode;
import com.scigraphrag.core.modules.authorization.service.ProjectPermissionService;
import com.scigraphrag.core.modules.identity.enums.UserStatus;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import com.scigraphrag.core.modules.project.entity.ProjectEntity;
import com.scigraphrag.core.modules.project.entity.ProjectMemberEntity;
import com.scigraphrag.core.modules.project.enums.*;
import com.scigraphrag.core.modules.project.repository.ProjectJpaRepository;
import com.scigraphrag.core.modules.project.repository.ProjectMemberJpaRepository;
import com.scigraphrag.core.modules.project.service.impl.MemberServiceImpl;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;

class MemberServiceTest {
    private final Instant now = Instant.parse("2026-10-22T01:00:00Z");
    private final UUID projectId = UUID.randomUUID();
    private final UUID ownerUserId = UUID.randomUUID();
    private final UUID memberUserId = UUID.randomUUID();
    private final ProjectMemberJpaRepository members = mock(ProjectMemberJpaRepository.class);
    private final ProjectJpaRepository projects = mock(ProjectJpaRepository.class);
    private final IdentityDirectoryService identities = mock(IdentityDirectoryService.class);
    private final ProjectPermissionService permissions = mock(ProjectPermissionService.class);
    private final AuditService audit = mock(AuditService.class);
    private MemberService service;
    private ProjectMemberEntity owner;
    private ProjectMemberEntity member;

    @BeforeEach
    void setUp() {
        owner =
                ProjectMemberEntity.create(
                        UUID.randomUUID(), projectId, ownerUserId, ProjectRole.OWNER, now);
        member =
                ProjectMemberEntity.create(
                        UUID.randomUUID(), projectId, memberUserId, ProjectRole.RESEARCHER, now);
        service =
                new MemberServiceImpl(
                        members,
                        projects,
                        identities,
                        permissions,
                        audit,
                        Clock.fixed(now, ZoneOffset.UTC));
        when(projects.findById(projectId))
                .thenReturn(
                        Optional.of(
                                ProjectEntity.create(
                                        projectId, "Project", null, ownerUserId, now)));
        when(projects.findForUpdate(projectId))
                .thenReturn(
                        Optional.of(
                                ProjectEntity.create(
                                        projectId, "Project", null, ownerUserId, now)));
        when(identities.isActive(ownerUserId)).thenReturn(true);
        when(identities.isActive(memberUserId)).thenReturn(true);
        when(members.findByProjectIdAndUserIdAndStatus(projectId, ownerUserId, MemberStatus.ACTIVE))
                .thenReturn(Optional.of(owner));
        when(permissions.allows(
                        owner.getId(), ProjectRole.OWNER, ProjectPermissionCode.MEMBER_MANAGE))
                .thenReturn(true);
        when(members.findByIdAndProjectIdForUpdate(member.getId(), projectId))
                .thenReturn(Optional.of(member));
        when(identities.findById(memberUserId))
                .thenReturn(
                        Optional.of(
                                new IdentityDirectoryService.UserAccount(
                                        memberUserId,
                                        "member@gmail.com",
                                        "Member",
                                        UserStatus.ACTIVE)));
        when(permissions.resolve(any(), any())).thenReturn(List.of("PAPER_VIEW"));
        when(permissions.overrides(any())).thenReturn(List.of());
    }

    @Test
    void changesOnlyNonOwnerRoleAndAuditsActualMutation() {
        MemberService.MemberView changed =
                service.changeRole(ownerUserId, projectId, member.getId(), ProjectRole.CURATOR);

        assertThat(changed.role()).isEqualTo(ProjectRole.CURATOR);
        verify(audit)
                .record(
                        ownerUserId,
                        owner.getId(),
                        projectId,
                        "PROJECT_MEMBER_ROLE_CHANGED",
                        "PROJECT_MEMBER",
                        member.getId(),
                        null);

        clearInvocations(audit);
        service.changeRole(ownerUserId, projectId, member.getId(), ProjectRole.CURATOR);
        verifyNoInteractions(audit);
    }

    @Test
    void replacesValidatedOverridesAndAudits() {
        List<ProjectPermissionService.OverrideDraft> requested =
                List.of(
                        new ProjectPermissionService.OverrideDraft(
                                "PAPER_VIEW", PermissionEffect.DENY, "Restricted"));

        service.replaceOverrides(ownerUserId, projectId, member.getId(), requested);

        verify(permissions).replaceOverrides(member.getId(), owner.getId(), requested, now);
        verify(audit)
                .record(
                        ownerUserId,
                        owner.getId(),
                        projectId,
                        "PROJECT_MEMBER_PERMISSION_OVERRIDES_REPLACED",
                        "PROJECT_MEMBER",
                        member.getId(),
                        null);
    }

    @Test
    void removesNonOwnerWithoutDeletingHistoricalMembershipAndAudits() {
        service.remove(ownerUserId, projectId, member.getId());

        assertThat(member.getStatus()).isEqualTo(MemberStatus.REMOVED);
        assertThat(member.getRemovedAt()).isEqualTo(now);
        verify(permissions).clearOverrides(member.getId());
        verify(members).saveAndFlush(member);
        verify(members, never()).delete(any());
        verify(audit)
                .record(
                        ownerUserId,
                        owner.getId(),
                        projectId,
                        "PROJECT_MEMBER_REMOVED",
                        "PROJECT_MEMBER",
                        member.getId(),
                        null);
    }

    @Test
    void rejectsEveryOwnerMutationAndPreservesActiveOwnerInvariant() {
        when(members.findByIdAndProjectIdForUpdate(owner.getId(), projectId))
                .thenReturn(Optional.of(owner));

        assertThatThrownBy(
                        () ->
                                service.changeRole(
                                        ownerUserId,
                                        projectId,
                                        owner.getId(),
                                        ProjectRole.RESEARCHER))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("Owner membership cannot be changed");
        assertThatThrownBy(() -> service.remove(ownerUserId, projectId, owner.getId()))
                .hasMessageContaining("Owner membership cannot be changed");
        assertThatThrownBy(
                        () ->
                                service.replaceOverrides(
                                        ownerUserId, projectId, owner.getId(), List.of()))
                .hasMessageContaining("Owner membership cannot be changed");
        assertThat(owner.getRole()).isEqualTo(ProjectRole.OWNER);
        assertThat(owner.getStatus()).isEqualTo(MemberStatus.ACTIVE);
        verifyNoInteractions(audit);
    }

    @Test
    void listsOnlyActiveMembersWithIdentityAndEffectivePermission() {
        when(permissions.allows(
                        owner.getId(), ProjectRole.OWNER, ProjectPermissionCode.PROJECT_VIEW))
                .thenReturn(true);
        when(members.findAllByProjectIdAndStatus(eq(projectId), eq(MemberStatus.ACTIVE), any()))
                .thenReturn(new PageImpl<>(List.of(owner, member)));

        MemberService.MemberPage result = service.list(ownerUserId, projectId, 0, 500);

        assertThat(result.items()).hasSize(2);
        assertThat(result.items().get(1).userEmail()).isEqualTo("member@gmail.com");
        assertThat(result.page().size()).isEqualTo(2);
    }

    @Test
    void deniesNonMemberCatalogAndNonOwnerManagement() {
        when(members.findByProjectIdAndUserIdAndStatus(
                        projectId, memberUserId, MemberStatus.ACTIVE))
                .thenReturn(Optional.of(member));
        when(permissions.allows(
                        member.getId(), ProjectRole.RESEARCHER, ProjectPermissionCode.PROJECT_VIEW))
                .thenReturn(false);

        assertThatThrownBy(() -> service.permissionCatalog(memberUserId, projectId))
                .hasMessage("Required Project permission is missing");
        assertThatThrownBy(
                        () ->
                                service.changeRole(
                                        memberUserId,
                                        projectId,
                                        member.getId(),
                                        ProjectRole.CURATOR))
                .hasMessage("Project Owner permission is required");
    }

    @Test
    void nonOwnerLeavesAndOldAccessIsImmediatelyDenied() {
        when(members.findActiveByProjectIdAndUserIdForUpdate(projectId, memberUserId))
                .thenReturn(Optional.of(member));

        service.leave(memberUserId, projectId);

        assertThat(member.getStatus()).isEqualTo(MemberStatus.LEFT);
        assertThat(member.getRemovedAt()).isEqualTo(now);
        verify(permissions).clearOverrides(member.getId());
        verify(members).saveAndFlush(member);
        verify(audit)
                .record(
                        memberUserId,
                        member.getId(),
                        projectId,
                        "PROJECT_MEMBER_LEFT",
                        "PROJECT_MEMBER",
                        member.getId(),
                        null);

        when(members.findByProjectIdAndUserIdAndStatus(
                        projectId, memberUserId, MemberStatus.ACTIVE))
                .thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.permissionCatalog(memberUserId, projectId))
                .hasMessage("Active Project membership is required");
    }

    @Test
    void ownerCannotLeaveAndCrossProjectMemberIdIsNotMutable() {
        when(members.findActiveByProjectIdAndUserIdForUpdate(projectId, ownerUserId))
                .thenReturn(Optional.of(owner));
        assertThatThrownBy(() -> service.leave(ownerUserId, projectId))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("transfer ownership");

        UUID foreignMemberId = UUID.randomUUID();
        when(members.findByIdAndProjectIdForUpdate(foreignMemberId, projectId))
                .thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.remove(ownerUserId, projectId, foreignMemberId))
                .isInstanceOf(ApiException.class)
                .hasMessage("Project member was not found");
    }
}
