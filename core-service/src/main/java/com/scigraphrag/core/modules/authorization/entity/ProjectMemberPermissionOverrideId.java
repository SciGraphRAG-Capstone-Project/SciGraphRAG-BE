package com.scigraphrag.core.modules.authorization.entity;

import java.io.Serializable;
import java.util.UUID;

public record ProjectMemberPermissionOverrideId(UUID projectMemberId, UUID permissionId)
        implements Serializable {}
