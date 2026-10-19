package com.scigraphrag.core.modules.identity.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record ConfirmOtpRequest(
        @Email @NotBlank String email, @NotBlank @Pattern(regexp = "\\d{6}") String otp) {}
