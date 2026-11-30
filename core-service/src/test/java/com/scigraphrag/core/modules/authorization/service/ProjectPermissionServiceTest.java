package com.scigraphrag.core.modules.authorization.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.authorization.entity.*;
import com.scigraphrag.core.modules.authorization.enums.PermissionEffect;
import com.scigraphrag.core.modules.authorization.enums.ProjectPermissionCode;
import com.scigraphrag.core.modules.authorization.repository.*;
import com.scigraphrag.core.modules.authorization.service.impl.ProjectPermissionServiceImpl;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ProjectPermissionServiceTest {
    @Test
    void storesAnEmptyNoteWhenOverrideReasonIsMissing() {
        PermissionJpaRepository permissions = mock(PermissionJpaRepository.class);
        ProjectRolePermissionJpaRepository defaults =
                mock(ProjectRolePermissionJpaRepository.class);
        ProjectMemberPermissionOverrideJpaRepository overrides =
                mock(ProjectMemberPermissionOverrideJpaRepository.class);
        ProjectPermissionService service =
                new ProjectPermissionServiceImpl(permissions, defaults, overrides);
        UUID permissionId = UUID.randomUUID();
        PermissionEntity permission = permission(permissionId, "PAPER_VIEW");
        when(permission.isActive()).thenReturn(true);
        when(permission.isCustomizable()).thenReturn(true);
        when(permissions.findAllByCodeInAndActiveTrue(any())).thenReturn(List.of(permission));

        service.applyInitialOverrides(
                UUID.randomUUID(),
                UUID.randomUUID(),
                List.of(
                        new ProjectPermissionService.OverrideDraft(
                                "PAPER_VIEW", PermissionEffect.ALLOW, null)),
                Instant.parse("2026-11-30T00:00:00Z"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Iterable<ProjectMemberPermissionOverrideEntity>> saved =
                ArgumentCaptor.forClass(Iterable.class);
        verify(overrides).saveAll(saved.capture());
        assertThat(saved.getValue())
                .singleElement()
                .extracting(ProjectMemberPermissionOverrideEntity::getReason)
                .isEqualTo("");
    }

    @Test
    void acceptsMissingOverridesAsNoOp() {
        PermissionJpaRepository permissions = mock(PermissionJpaRepository.class);
        ProjectRolePermissionJpaRepository defaults =
                mock(ProjectRolePermissionJpaRepository.class);
        ProjectMemberPermissionOverrideJpaRepository overrides =
                mock(ProjectMemberPermissionOverrideJpaRepository.class);
        ProjectPermissionService service =
                new ProjectPermissionServiceImpl(permissions, defaults, overrides);

        service.validateOverrides(null);
        service.validateOverrides(List.of());
        service.applyInitialOverrides(
                UUID.randomUUID(), UUID.randomUUID(), null, Instant.parse("2026-11-08T00:00:00Z"));

        verifyNoInteractions(permissions, defaults, overrides);
    }

    @Test
    void rejectsDuplicateUnknownAndNonCustomizableOverrides() {
        PermissionJpaRepository permissions = mock(PermissionJpaRepository.class);
        ProjectRolePermissionJpaRepository defaults =
                mock(ProjectRolePermissionJpaRepository.class);
        ProjectMemberPermissionOverrideJpaRepository overrides =
                mock(ProjectMemberPermissionOverrideJpaRepository.class);
        ProjectPermissionService service =
                new ProjectPermissionServiceImpl(permissions, defaults, overrides);
        ProjectPermissionService.OverrideDraft draft =
                new ProjectPermissionService.OverrideDraft(
                        "PAPER_VIEW", PermissionEffect.ALLOW, "Needed");

        assertThatThrownBy(() -> service.validateOverrides(List.of(draft, draft)))
                .isInstanceOf(ApiException.class);

        when(permissions.findAllByCodeInAndActiveTrue(any())).thenReturn(List.of());
        assertThatThrownBy(() -> service.validateOverrides(List.of(draft)))
                .isInstanceOf(ApiException.class);

        PermissionEntity protectedPermission = permission(UUID.randomUUID(), "PAPER_VIEW");
        when(protectedPermission.isCustomizable()).thenReturn(false);
        when(permissions.findAllByCodeInAndActiveTrue(any()))
                .thenReturn(List.of(protectedPermission));
        assertThatThrownBy(() -> service.validateOverrides(List.of(draft)))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void hidesOverridesWhosePermissionDefinitionWasRemoved() {
        PermissionJpaRepository permissions = mock(PermissionJpaRepository.class);
        ProjectRolePermissionJpaRepository defaults =
                mock(ProjectRolePermissionJpaRepository.class);
        ProjectMemberPermissionOverrideJpaRepository overrides =
                mock(ProjectMemberPermissionOverrideJpaRepository.class);
        ProjectPermissionService service =
                new ProjectPermissionServiceImpl(permissions, defaults, overrides);
        UUID memberId = UUID.randomUUID();
        ProjectMemberPermissionOverrideEntity orphan =
                mock(ProjectMemberPermissionOverrideEntity.class);
        when(orphan.getPermissionId()).thenReturn(UUID.randomUUID());
        when(orphan.getEffect()).thenReturn(PermissionEffect.ALLOW);
        when(orphan.getReason()).thenReturn("Legacy");
        when(orphan.getCreatedAt()).thenReturn(Instant.parse("2026-11-08T00:00:00Z"));
        when(permissions.findAllByOrderByCodeAsc()).thenReturn(List.of());
        when(overrides.findAllByProjectMemberId(memberId)).thenReturn(List.of(orphan));

        assertThat(service.overrides(memberId)).isEmpty();
    }

    @Test
    void ownerReceivesOnlyActiveCatalogPermissions() {
        PermissionJpaRepository permissions = mock(PermissionJpaRepository.class);
        ProjectRolePermissionJpaRepository defaults =
                mock(ProjectRolePermissionJpaRepository.class);
        ProjectMemberPermissionOverrideJpaRepository overrides =
                mock(ProjectMemberPermissionOverrideJpaRepository.class);
        ProjectPermissionService service =
                new ProjectPermissionServiceImpl(permissions, defaults, overrides);
        PermissionEntity permission = mock(PermissionEntity.class);
        when(permission.getId()).thenReturn(UUID.randomUUID());
        when(permission.getCode()).thenReturn("PROJECT_METADATA_EDIT");
        when(permissions.findAllByActiveTrueOrderByCodeAsc()).thenReturn(List.of(permission));

        assertThat(service.resolve(UUID.randomUUID(), ProjectRole.OWNER))
                .containsExactly("PROJECT_METADATA_EDIT");
        assertThat(
                        service.allows(
                                UUID.randomUUID(),
                                ProjectRole.OWNER,
                                ProjectPermissionCode.PROJECT_METADATA_EDIT))
                .isTrue();
        assertThat(
                        service.allows(
                                UUID.randomUUID(),
                                ProjectRole.OWNER,
                                ProjectPermissionCode.PROJECT_VIEW))
                .isFalse();
    }

    @Test
    void overrideReplacesRoleDefaultAndUnknownPermissionIsDenied() {
        PermissionJpaRepository permissions = mock(PermissionJpaRepository.class);
        ProjectRolePermissionJpaRepository defaults =
                mock(ProjectRolePermissionJpaRepository.class);
        ProjectMemberPermissionOverrideJpaRepository overrides =
                mock(ProjectMemberPermissionOverrideJpaRepository.class);
        ProjectPermissionService service =
                new ProjectPermissionServiceImpl(permissions, defaults, overrides);
        UUID memberId = UUID.randomUUID();
        UUID allowedId = UUID.randomUUID();
        UUID deniedId = UUID.randomUUID();
        PermissionEntity allowed = permission(allowedId, "PROJECT_VIEW");
        PermissionEntity denied = permission(deniedId, "PROJECT_METADATA_EDIT");
        when(denied.isCustomizable()).thenReturn(true);
        ProjectRolePermissionEntity defaultAllow = mock(ProjectRolePermissionEntity.class);
        when(defaultAllow.getPermissionId()).thenReturn(allowedId);
        when(defaultAllow.getEffect()).thenReturn(PermissionEffect.ALLOW);
        ProjectRolePermissionEntity defaultDenied = mock(ProjectRolePermissionEntity.class);
        when(defaultDenied.getPermissionId()).thenReturn(deniedId);
        when(defaultDenied.getEffect()).thenReturn(PermissionEffect.ALLOW);
        ProjectMemberPermissionOverrideEntity deny =
                mock(ProjectMemberPermissionOverrideEntity.class);
        when(deny.getPermissionId()).thenReturn(deniedId);
        when(deny.getEffect()).thenReturn(PermissionEffect.DENY);
        when(permissions.findAllByActiveTrueOrderByCodeAsc()).thenReturn(List.of(allowed, denied));
        when(defaults.findAllByRole(ProjectRole.RESEARCHER))
                .thenReturn(List.of(defaultAllow, defaultDenied));
        when(overrides.findAllByProjectMemberId(memberId)).thenReturn(List.of(deny));

        assertThat(service.resolve(memberId, ProjectRole.RESEARCHER))
                .containsExactly("PROJECT_VIEW");
        assertThat(
                        service.allows(
                                memberId,
                                ProjectRole.RESEARCHER,
                                ProjectPermissionCode.PROJECT_METADATA_EDIT))
                .isFalse();
    }

    @Test
    void historicalDenyCannotRevokeProtectedPaperDownload() {
        PermissionJpaRepository permissions = mock(PermissionJpaRepository.class);
        ProjectRolePermissionJpaRepository defaults =
                mock(ProjectRolePermissionJpaRepository.class);
        ProjectMemberPermissionOverrideJpaRepository overrides =
                mock(ProjectMemberPermissionOverrideJpaRepository.class);
        ProjectPermissionService service =
                new ProjectPermissionServiceImpl(permissions, defaults, overrides);
        UUID memberId = UUID.randomUUID();
        UUID downloadId = UUID.randomUUID();
        PermissionEntity download = permission(downloadId, "PAPER_CONTENT_DOWNLOAD");
        ProjectRolePermissionEntity defaultAllow = mock(ProjectRolePermissionEntity.class);
        when(defaultAllow.getPermissionId()).thenReturn(downloadId);
        when(defaultAllow.getEffect()).thenReturn(PermissionEffect.ALLOW);
        ProjectMemberPermissionOverrideEntity oldDeny =
                mock(ProjectMemberPermissionOverrideEntity.class);
        when(oldDeny.getPermissionId()).thenReturn(downloadId);
        when(permissions.findAllByActiveTrueOrderByCodeAsc()).thenReturn(List.of(download));
        when(defaults.findAllByRole(ProjectRole.CURATOR)).thenReturn(List.of(defaultAllow));
        when(overrides.findAllByProjectMemberId(memberId)).thenReturn(List.of(oldDeny));

        assertThat(
                        service.allows(
                                memberId,
                                ProjectRole.CURATOR,
                                ProjectPermissionCode.PAPER_CONTENT_DOWNLOAD))
                .isTrue();
    }

    @Test
    void exposesRoleDefaultsAndReplacesAuditableMemberOverrides() {
        PermissionJpaRepository permissions = mock(PermissionJpaRepository.class);
        ProjectRolePermissionJpaRepository defaults =
                mock(ProjectRolePermissionJpaRepository.class);
        ProjectMemberPermissionOverrideJpaRepository overrides =
                mock(ProjectMemberPermissionOverrideJpaRepository.class);
        ProjectPermissionService service =
                new ProjectPermissionServiceImpl(permissions, defaults, overrides);
        UUID permissionId = UUID.randomUUID();
        UUID memberId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        Instant now = Instant.parse("2026-10-22T00:00:00Z");
        PermissionEntity permission = permission(permissionId, "PAPER_VIEW");
        when(permission.getName()).thenReturn("View paper");
        when(permission.getResourceScope()).thenReturn("PROJECT");
        when(permission.isActive()).thenReturn(true);
        when(permission.isCustomizable()).thenReturn(true);
        when(permissions.findAllByOrderByCodeAsc()).thenReturn(List.of(permission));
        when(permissions.findAllByCodeInAndActiveTrue(any())).thenReturn(List.of(permission));
        ProjectRolePermissionEntity roleDefault = mock(ProjectRolePermissionEntity.class);
        when(roleDefault.getRole()).thenReturn(ProjectRole.RESEARCHER);
        when(roleDefault.getPermissionId()).thenReturn(permissionId);
        when(roleDefault.getEffect()).thenReturn(PermissionEffect.ALLOW);
        when(defaults.findAll()).thenReturn(List.of(roleDefault));
        ProjectMemberPermissionOverrideEntity existing =
                mock(ProjectMemberPermissionOverrideEntity.class);
        when(existing.getPermissionId()).thenReturn(permissionId);
        when(existing.getEffect()).thenReturn(PermissionEffect.DENY);
        when(existing.getReason()).thenReturn("Restricted");
        when(existing.getCreatedAt()).thenReturn(now);
        when(overrides.findAllByProjectMemberId(memberId)).thenReturn(List.of(existing));
        List<ProjectPermissionService.OverrideDraft> requested =
                List.of(
                        new ProjectPermissionService.OverrideDraft(
                                "PAPER_VIEW", PermissionEffect.DENY, "Restricted"));

        service.replaceOverrides(memberId, ownerId, requested, now);

        verify(overrides).deleteAllByProjectMemberId(memberId);
        verify(overrides).saveAll(anyList());
        assertThat(service.overrides(memberId))
                .singleElement()
                .satisfies(value -> assertThat(value.permissionCode()).isEqualTo("PAPER_VIEW"));
        assertThat(service.catalog())
                .singleElement()
                .satisfies(
                        value -> {
                            assertThat(value.ownerDefault()).isEqualTo(PermissionEffect.ALLOW);
                            assertThat(value.researcherDefault()).isEqualTo(PermissionEffect.ALLOW);
                            assertThat(value.curatorDefault()).isEqualTo(PermissionEffect.DENY);
                        });
    }

    private PermissionEntity permission(UUID id, String code) {
        PermissionEntity permission = mock(PermissionEntity.class);
        when(permission.getId()).thenReturn(id);
        when(permission.getCode()).thenReturn(code);
        return permission;
    }
}
