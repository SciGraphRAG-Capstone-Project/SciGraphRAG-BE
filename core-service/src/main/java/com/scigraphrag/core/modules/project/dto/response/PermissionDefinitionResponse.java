package com.scigraphrag.core.modules.project.dto.response;

public record PermissionDefinitionResponse(
        String code,
        String name,
        String description,
        String resourceScope,
        boolean active,
        boolean protectedPermission,
        boolean customizable,
        RoleDefaultsResponse roleDefaults) {}
