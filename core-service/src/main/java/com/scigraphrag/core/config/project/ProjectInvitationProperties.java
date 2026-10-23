package com.scigraphrag.core.config.project;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "core.project.invitation")
public record ProjectInvitationProperties(
        @NotNull Duration lifetime, @NotBlank @Size(min = 32) String tokenPepper) {
    public ProjectInvitationProperties {
        if (lifetime == null || lifetime.isZero() || lifetime.isNegative()) {
            throw new IllegalArgumentException("Invitation lifetime must be positive");
        }
    }
}
