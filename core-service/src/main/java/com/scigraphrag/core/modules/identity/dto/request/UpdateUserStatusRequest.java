package com.scigraphrag.core.modules.identity.dto.request;

import com.scigraphrag.core.modules.identity.enums.UserStatus;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record UpdateUserStatusRequest(
        @NotNull UserStatus status, @NotBlank @Size(max = 2000) String reason) {}
