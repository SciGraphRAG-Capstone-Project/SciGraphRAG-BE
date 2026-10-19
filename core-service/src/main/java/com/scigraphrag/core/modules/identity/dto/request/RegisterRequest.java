package com.scigraphrag.core.modules.identity.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record RegisterRequest(
        @Email @NotBlank String email,
        @NotBlank @Size(min = 12, max = 128) String password,
        @NotBlank @Size(max = 200) String displayName) {}
