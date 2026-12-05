package com.scigraphrag.core.config.email;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "core.email")
public record CoreEmailProperties(
        String transport,
        String host,
        Integer port,
        String username,
        String password,
        boolean authenticationRequired,
        @NotBlank @Email String from,
        String resendApiKey,
        String resendApiBaseUrl) {

    public CoreEmailProperties {
        if (transport == null || transport.isBlank()) transport = "smtp";
        if (resendApiBaseUrl == null || resendApiBaseUrl.isBlank()) {
            resendApiBaseUrl = "https://api.resend.com";
        }
    }

    @AssertTrue(message = "Email transport credentials are missing or invalid") public boolean isCredentialConfigurationValid() {
        if ("resend".equalsIgnoreCase(transport)) return supplied(resendApiKey);
        if (!"smtp".equalsIgnoreCase(transport)) return false;
        if (!supplied(host) || port == null || port < 1 || port > 65535) return false;
        if (!authenticationRequired) return true;
        return supplied(username) && supplied(password);
    }

    private static boolean supplied(String value) {
        return value != null && !value.isBlank() && !value.startsWith("${");
    }
}
