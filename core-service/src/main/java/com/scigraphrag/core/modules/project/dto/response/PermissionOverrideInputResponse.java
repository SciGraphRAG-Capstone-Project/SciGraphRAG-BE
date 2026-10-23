package com.scigraphrag.core.modules.project.dto.response;

import com.scigraphrag.core.modules.authorization.enums.PermissionEffect;

public record PermissionOverrideInputResponse(
        String permissionCode, PermissionEffect effect, String reason) {}
