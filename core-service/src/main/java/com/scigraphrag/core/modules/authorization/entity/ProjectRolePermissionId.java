package com.scigraphrag.core.modules.authorization.entity;

import com.scigraphrag.core.modules.project.enums.ProjectRole;
import java.io.Serializable;
import java.util.UUID;

public record ProjectRolePermissionId(ProjectRole role, UUID permissionId)
        implements Serializable {}
