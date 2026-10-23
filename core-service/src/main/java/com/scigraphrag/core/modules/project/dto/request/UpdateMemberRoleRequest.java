package com.scigraphrag.core.modules.project.dto.request;

import com.scigraphrag.core.modules.project.enums.InvitableProjectRole;
import jakarta.validation.constraints.NotNull;

public record UpdateMemberRoleRequest(@NotNull InvitableProjectRole role) {}
