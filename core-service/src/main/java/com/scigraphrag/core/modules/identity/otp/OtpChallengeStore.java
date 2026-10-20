package com.scigraphrag.core.modules.identity.otp;

import com.scigraphrag.core.modules.identity.entity.EmailVerificationOtpEntity;
import com.scigraphrag.core.modules.identity.enums.OtpStatus;
import com.scigraphrag.core.modules.identity.repository.EmailVerificationOtpJpaRepository;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
public class OtpChallengeStore {
    private final EmailVerificationOtpJpaRepository challenges;

    @Transactional
    public void replace(EmailVerificationOtpEntity replacement) {
        challenges
                .findByNormalizedEmailAndPurposeAndStatus(
                        replacement.getNormalizedEmail(),
                        replacement.getPurpose(),
                        OtpStatus.PENDING)
                .ifPresent(EmailVerificationOtpEntity::expire);
        challenges.save(replacement);
    }

    @Transactional
    public VerificationResult verify(
            String email,
            OtpPurpose purpose,
            Instant now,
            java.util.function.Predicate<String> digestMatches) {
        Optional<EmailVerificationOtpEntity> found =
                challenges.findByNormalizedEmailAndPurposeAndStatus(
                        email, purpose, OtpStatus.PENDING);
        if (found.isEmpty()) return VerificationResult.REJECTED;
        EmailVerificationOtpEntity challenge = found.orElseThrow();
        if (!challenge.getExpiresAt().isAfter(now)) {
            challenge.expire();
            return VerificationResult.REJECTED;
        }
        if (!digestMatches.test(challenge.getOtpHash())) {
            challenge.recordFailure();
            return VerificationResult.REJECTED;
        }
        challenge.verify(now);
        return VerificationResult.VERIFIED;
    }

    @Transactional
    public Optional<PendingChallenge> pendingChallenge(String email, OtpPurpose purpose) {
        return challenges
                .findByNormalizedEmailAndPurposeAndStatus(email, purpose, OtpStatus.PENDING)
                .map(
                        challenge ->
                                new PendingChallenge(
                                        challenge.getId(),
                                        challenge.getExpiresAt(),
                                        challenge.getResendAvailableAt()));
    }

    public record PendingChallenge(UUID id, Instant expiresAt, Instant resendAvailableAt) {}

    public enum VerificationResult {
        VERIFIED,
        REJECTED
    }
}
