package com.scigraphrag.core.modules.identity.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ResendOtpRequest(@Email @NotBlank @Size(max = 254) String email) {}
