package com.scigraphrag.core.modules.identity.entity;

import com.scigraphrag.core.modules.identity.enums.OtpStatus;
import com.scigraphrag.core.modules.identity.otp.OtpPurpose;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "email_verification_otps")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class EmailVerificationOtpEntity {

    @Id private UUID id;

    @Column(name = "normalized_email", nullable = false, length = 320)
    private String normalizedEmail;

    @Enumerated(EnumType.STRING)
    @Column(name = "purpose", nullable = false, length = 32)
    private OtpPurpose purpose;

    @Column(name = "otp_hash", nullable = false, length = 128)
    private String otpHash;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private OtpStatus status;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "attempt_count", nullable = false)
    private int attemptCount;

    @Column(name = "max_attempts", nullable = false)
    private int maxAttempts;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "verified_at")
    private Instant verifiedAt;

    @Column(name = "resend_available_at", nullable = false)
    private Instant resendAvailableAt;

    public static EmailVerificationOtpEntity create(
            UUID id,
            String normalizedEmail,
            OtpPurpose purpose,
            String otpHash,
            Instant expiresAt,
            int maxAttempts,
            Instant createdAt,
            Instant resendAvailableAt) {
        return new EmailVerificationOtpEntity(
                id,
                normalizedEmail,
                purpose,
                otpHash,
                OtpStatus.PENDING,
                expiresAt,
                0,
                maxAttempts,
                createdAt,
                null,
                resendAvailableAt);
    }

    public void expire() {
        if (status == OtpStatus.PENDING) status = OtpStatus.EXPIRED;
    }

    public void recordFailure() {
        attemptCount++;
        if (attemptCount >= maxAttempts) status = OtpStatus.LOCKED;
    }

    public void verify(Instant now) {
        status = OtpStatus.VERIFIED;
        verifiedAt = now;
    }
}
