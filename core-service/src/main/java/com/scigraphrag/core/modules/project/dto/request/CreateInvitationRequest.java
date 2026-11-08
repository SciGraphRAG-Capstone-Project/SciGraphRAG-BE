package com.scigraphrag.core.modules.project.dto.request;

import com.scigraphrag.core.modules.project.enums.InvitableProjectRole;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record CreateInvitationRequest(
        @Email @NotBlank @Size(max = 254) String email, @NotNull InvitableProjectRole role) {}
