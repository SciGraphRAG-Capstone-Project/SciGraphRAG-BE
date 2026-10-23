package com.scigraphrag.core.modules.project.dto.response;

import com.scigraphrag.core.modules.authorization.enums.PermissionEffect;

public record RoleDefaultsResponse(
        PermissionEffect OWNER, PermissionEffect RESEARCHER, PermissionEffect CURATOR) {}
