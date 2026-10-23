package com.scigraphrag.core.modules.authorization.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.scigraphrag.core.modules.authorization.entity.*;
import com.scigraphrag.core.modules.authorization.enums.PermissionEffect;
import com.scigraphrag.core.modules.authorization.repository.*;
import com.scigraphrag.core.modules.authorization.service.impl.ProjectPermissionServiceImpl;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ProjectPermissionServiceTest {
    @Test
    void ownerAlwaysAllowedAndReceivesActiveCatalog() {
        PermissionJpaRepository permissions = mock(PermissionJpaRepository.class);
        ProjectRolePermissionJpaRepository defaults =
                mock(ProjectRolePermissionJpaRepository.class);
        ProjectMemberPermissionOverrideJpaRepository overrides =
                mock(ProjectMemberPermissionOverrideJpaRepository.class);
        ProjectPermissionService service =
                new ProjectPermissionServiceImpl(permissions, defaults, overrides);
        PermissionEntity permission = mock(PermissionEntity.class);
        when(permission.getId()).thenReturn(UUID.randomUUID());
        when(permission.getCode()).thenReturn("PROJECT_EDIT");
        when(permissions.findAllByActiveTrueOrderByCodeAsc()).thenReturn(List.of(permission));

        assertThat(service.resolve(UUID.randomUUID(), ProjectRole.OWNER))
                .containsExactly("PROJECT_EDIT");
        assertThat(service.allows(UUID.randomUUID(), ProjectRole.OWNER, "ANY_OWNER_PERMISSION"))
                .isTrue();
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
        PermissionEntity denied = permission(deniedId, "PROJECT_EDIT");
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
        assertThat(service.allows(memberId, ProjectRole.RESEARCHER, "PROJECT_EDIT")).isFalse();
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
