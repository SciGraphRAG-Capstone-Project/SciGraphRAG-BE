package com.scigraphrag.core.config.security;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "core.auth")
public record AuthPolicyProperties(
        @NotNull Duration accessTokenLifetime,
        @NotNull Duration refreshTokenLifetime,
        @Min(32) int refreshTokenBytes,
        @NotBlank String refreshCookieName,
        @NotBlank String refreshCookiePath,
        @NotBlank String refreshCookieSameSite,
        boolean refreshCookieSecure,
        @NotNull Duration otpLifetime,
        @NotNull Duration otpResendCooldown,
        @Min(1) int otpMaxAttempts,
        @Min(1) int loginMaxAttempts,
        @Min(100) int loginMaxTrackedKeys,
        @NotNull Duration loginAttemptWindow,
        @NotNull Duration loginLockDuration,
        @NotEmpty List<@NotBlank String> googleTrustedIssuers,
        @Min(0) @Max(86400) long corsMaxAgeSeconds) {

    public AuthPolicyProperties {
        requirePositive(accessTokenLifetime, "access-token-lifetime");
        if (accessTokenLifetime.compareTo(Duration.ofMinutes(15)) > 0) {
            throw new IllegalArgumentException("Access token lifetime must not exceed 15 minutes");
        }
        requirePositive(refreshTokenLifetime, "refresh-token-lifetime");
        requirePositive(otpLifetime, "otp-lifetime");
        requirePositive(otpResendCooldown, "otp-resend-cooldown");
        requirePositive(loginAttemptWindow, "login-attempt-window");
        requirePositive(loginLockDuration, "login-lock-duration");
        googleTrustedIssuers =
                googleTrustedIssuers == null ? List.of() : List.copyOf(googleTrustedIssuers);
    }

    private static void requirePositive(Duration value, String name) {
        if (value == null || value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
    }
}
