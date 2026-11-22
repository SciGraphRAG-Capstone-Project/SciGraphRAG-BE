package com.scigraphrag.core.modules.authorization.service;

import com.scigraphrag.core.modules.authorization.enums.PermissionEffect;
import com.scigraphrag.core.modules.authorization.enums.ProjectPermissionCode;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface ProjectPermissionService {
    List<String> resolve(UUID memberId, ProjectRole role);

    boolean allows(UUID memberId, ProjectRole role, ProjectPermissionCode permissionCode);

    void validateOverrides(List<OverrideDraft> overrides);

    void applyInitialOverrides(
            UUID memberId, UUID grantedByMemberId, List<OverrideDraft> overrides, Instant now);

    void clearOverrides(UUID memberId);

    void replaceOverrides(
            UUID memberId, UUID grantedByMemberId, List<OverrideDraft> overrides, Instant now);

    List<OverrideView> overrides(UUID memberId);

    List<PermissionDefinitionView> catalog();

    record OverrideDraft(String permissionCode, PermissionEffect effect, String reason) {}

    record OverrideView(
            String permissionCode, PermissionEffect effect, String reason, Instant createdAt) {}

    record PermissionDefinitionView(
            String code,
            String name,
            String description,
            String resourceScope,
            boolean active,
            boolean protectedPermission,
            boolean customizable,
            PermissionEffect ownerDefault,
            PermissionEffect researcherDefault,
            PermissionEffect curatorDefault) {}
}
