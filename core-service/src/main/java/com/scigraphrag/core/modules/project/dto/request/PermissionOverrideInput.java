package com.scigraphrag.core.modules.project.dto.request;

import com.scigraphrag.core.modules.authorization.enums.PermissionEffect;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record PermissionOverrideInput(
        @NotBlank @Pattern(regexp = "^[A-Z][A-Z0-9_]{2,63}$") String permissionCode,
        @NotNull PermissionEffect effect,
        @NotBlank @Size(max = 500) String reason) {}
