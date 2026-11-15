package com.scigraphrag.core.config.workflow;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "core.workflow.seed")
public record WorkflowSeedProperties(
        boolean enabled,
        String ownerEmail,
        String ownerPassword,
        String ownerDisplayName,
        String researcherEmail,
        String researcherPassword,
        String researcherDisplayName,
        String curatorEmail,
        String curatorPassword,
        String curatorDisplayName) {

    public void validateEnabled() {
        if (!enabled) return;
        validateAccount("OWNER", ownerEmail, ownerPassword, ownerDisplayName);
        validateAccount("RESEARCHER", researcherEmail, researcherPassword, researcherDisplayName);
        validateAccount("CURATOR", curatorEmail, curatorPassword, curatorDisplayName);
        if (normalize(ownerEmail).equals(normalize(researcherEmail))
                || normalize(ownerEmail).equals(normalize(curatorEmail))
                || normalize(researcherEmail).equals(normalize(curatorEmail))) {
            throw new IllegalStateException("Workflow seed emails must be unique");
        }
    }

    private static void validateAccount(
            String label, String email, String password, String displayName) {
        if (email == null || email.isBlank() || !email.contains("@")) {
            throw new IllegalStateException(
                    "CORE_" + label + "_SEED_EMAIL is required when workflow seed is enabled");
        }
        if (password == null || password.length() < 12) {
            throw new IllegalStateException(
                    "CORE_" + label + "_SEED_PASSWORD must contain at least 12 characters");
        }
        if (displayName == null || displayName.isBlank()) {
            throw new IllegalStateException(
                    "CORE_"
                            + label
                            + "_SEED_DISPLAY_NAME is required when workflow seed is enabled");
        }
    }

    private static String normalize(String email) {
        return email.trim().toLowerCase(java.util.Locale.ROOT);
    }
}
