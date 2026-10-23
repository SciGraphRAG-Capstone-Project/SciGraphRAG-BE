package com.scigraphrag.core.modules.project.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

public record ReplacePermissionOverridesRequest(
        @NotNull @Size(max = 100) List<@Valid PermissionOverrideInput> overrides) {}
