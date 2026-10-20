package com.scigraphrag.core.config.email;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "core.email")
public record CoreEmailProperties(
        @NotBlank String host,
        @Min(1) int port,
        String username,
        String password,
        boolean authenticationRequired,
        @NotBlank @Email String from) {

    @AssertTrue(
            message =
                    "SMTP credentials must be supplied externally when authentication is required")
    public boolean isCredentialConfigurationValid() {
        if (host == null || host.startsWith("${")) return false;
        if (!authenticationRequired) return true;
        return supplied(username) && supplied(password);
    }

    private static boolean supplied(String value) {
        return value != null && !value.isBlank() && !value.startsWith("${");
    }
}
