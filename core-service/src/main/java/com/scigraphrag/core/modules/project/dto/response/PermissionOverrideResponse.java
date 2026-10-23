package com.scigraphrag.core.modules.project.dto.response;

import com.scigraphrag.core.modules.authorization.enums.PermissionEffect;
import java.time.Instant;

public record PermissionOverrideResponse(
        String permissionCode, PermissionEffect effect, String reason, Instant createdAt) {}
