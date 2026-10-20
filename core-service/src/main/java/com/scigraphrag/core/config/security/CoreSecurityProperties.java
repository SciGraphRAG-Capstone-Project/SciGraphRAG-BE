package com.scigraphrag.core.config.security;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "core.security")
public record CoreSecurityProperties(
        @NotBlank @Pattern(regexp = "(?s)^(?!\\$\\{).+$", message = "must be supplied externally")
                String jwtIssuer,
        @NotBlank @Pattern(regexp = "(?s)^(?!\\$\\{).+$", message = "must be supplied externally")
                String jwtAudience,
        @NotBlank @Pattern(regexp = "(?s)^(?!\\$\\{).+$", message = "must be supplied externally")
                String jwtPublicKey,
        @NotBlank @Pattern(regexp = "(?s)^(?!\\$\\{).+$", message = "must be supplied externally")
                String jwtPrivateKey,
        @NotBlank @Pattern(regexp = "(?s)^(?!\\$\\{).+$", message = "must be supplied externally")
                String refreshTokenPepper,
        @NotBlank @Pattern(regexp = "(?s)^(?!\\$\\{).+$", message = "must be supplied externally")
                String otpPepper,
        @NotBlank @Pattern(regexp = "(?s)^(?!\\$\\{).+$", message = "must be supplied externally")
                String googleClientId,
        @NotBlank @Pattern(regexp = "https://.+", message = "must be an HTTPS endpoint") String googleJwksUri,
        @NotBlank @Pattern(regexp = "https?://[^*]+", message = "must be an explicit origin") String webOrigin) {}
