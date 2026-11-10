package com.scigraphrag.core.config.admin;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "core.admin.seed")
public record AdminSeedProperties(
        boolean enabled, String email, String password, String displayName) {

    public void validateEnabled() {
        if (!enabled) return;
        if (email == null || email.isBlank() || !email.contains("@")) {
            throw new IllegalStateException(
                    "CORE_ADMIN_SEED_EMAIL is required when admin seed is enabled");
        }
        if (password == null || password.length() < 12) {
            throw new IllegalStateException(
                    "CORE_ADMIN_SEED_PASSWORD must contain at least 12 characters");
        }
        if (displayName == null || displayName.isBlank()) {
            throw new IllegalStateException(
                    "CORE_ADMIN_SEED_DISPLAY_NAME is required when admin seed is enabled");
        }
    }
}
