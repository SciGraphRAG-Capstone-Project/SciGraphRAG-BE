package com.scigraphrag.core.modules.identity.service;

import java.time.Instant;
import java.util.UUID;

/** Public application boundary for identity workflows. */
public interface AuthApplicationService {

    OtpChallenge register(String email, String password, String displayName);

    AuthenticatedUser confirm(String email, String code);

    OtpChallenge resend(String email);

    Session login(String email, String password, String fingerprint);

    Session google(String rawIdToken);

    Session refresh(String rawToken, String fingerprint);

    void logout(String rawToken);

    void logoutAll(UUID userId, String rawToken);

    void requestPasswordReset(String email);

    void confirmPasswordReset(String email, String code, String newPassword);

    void changePassword(UUID userId, String currentPassword, String newPassword);

    record AuthenticatedUser(
            UUID id,
            String email,
            String displayName,
            String role,
            String status,
            int tokenVersion,
            Instant createdAt,
            Instant updatedAt) {}

    record OtpChallenge(
            UUID id,
            String emailMasked,
            String purpose,
            Instant expiresAt,
            Instant resendAvailableAt) {}

    record Session(
            String accessToken,
            long accessExpiresInSeconds,
            String refreshToken,
            Instant refreshExpiresAt,
            AuthenticatedUser user) {}
}
