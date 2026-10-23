package com.scigraphrag.core.modules.identity.otp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.scigraphrag.core.modules.identity.entity.EmailVerificationOtpEntity;
import com.scigraphrag.core.modules.identity.enums.OtpStatus;
import com.scigraphrag.core.modules.identity.repository.EmailVerificationOtpJpaRepository;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OtpChallengeStoreTest {
    private static final Instant NOW = Instant.parse("2026-10-20T00:00:00Z");
    private final EmailVerificationOtpJpaRepository repository =
            mock(EmailVerificationOtpJpaRepository.class);
    private final OtpChallengeStore store = new OtpChallengeStore(repository);

    @Test
    void replacesPendingChallengeAndExposesCooldown() {
        EmailVerificationOtpEntity previous = challenge(NOW.plusSeconds(60));
        EmailVerificationOtpEntity replacement = challenge(NOW.plusSeconds(120));
        when(repository.findByNormalizedEmailAndPurposeAndStatus(
                        "a@example.com", OtpPurpose.REGISTRATION, OtpStatus.PENDING))
                .thenReturn(Optional.of(previous))
                .thenReturn(Optional.of(replacement));

        store.replace(replacement);

        assertThat(previous.getStatus()).isEqualTo(OtpStatus.EXPIRED);
        verify(repository).save(replacement);
        assertThat(store.pendingChallenge("a@example.com", OtpPurpose.REGISTRATION))
                .get()
                .extracting(OtpChallengeStore.PendingChallenge::resendAvailableAt)
                .isEqualTo(replacement.getResendAvailableAt());
    }

    @Test
    void rejectsMissingExpiredAndWrongChallengesAndLocksAtAttemptLimit() {
        when(repository.findByNormalizedEmailAndPurposeAndStatus(
                        "a@example.com", OtpPurpose.REGISTRATION, OtpStatus.PENDING))
                .thenReturn(Optional.empty());
        assertThat(store.verify("a@example.com", OtpPurpose.REGISTRATION, NOW, value -> true))
                .isEqualTo(OtpChallengeStore.VerificationResult.REJECTED);

        EmailVerificationOtpEntity expired = challenge(NOW);
        when(repository.findByNormalizedEmailAndPurposeAndStatus(
                        "b@example.com", OtpPurpose.REGISTRATION, OtpStatus.PENDING))
                .thenReturn(Optional.of(expired));
        assertThat(store.verify("b@example.com", OtpPurpose.REGISTRATION, NOW, value -> true))
                .isEqualTo(OtpChallengeStore.VerificationResult.REJECTED);
        assertThat(expired.getStatus()).isEqualTo(OtpStatus.EXPIRED);

        EmailVerificationOtpEntity wrong = challenge(NOW.plusSeconds(60));
        when(repository.findByNormalizedEmailAndPurposeAndStatus(
                        "c@example.com", OtpPurpose.REGISTRATION, OtpStatus.PENDING))
                .thenReturn(Optional.of(wrong));
        for (int attempt = 0; attempt < 5; attempt++) {
            assertThat(store.verify("c@example.com", OtpPurpose.REGISTRATION, NOW, value -> false))
                    .isEqualTo(OtpChallengeStore.VerificationResult.REJECTED);
        }
        assertThat(wrong.getStatus()).isEqualTo(OtpStatus.LOCKED);
    }

    @Test
    void verifiesMatchingChallengeAndHandlesNoCooldown() {
        EmailVerificationOtpEntity entity = challenge(NOW.plusSeconds(60));
        when(repository.findByNormalizedEmailAndPurposeAndStatus(
                        "a@example.com", OtpPurpose.REGISTRATION, OtpStatus.PENDING))
                .thenReturn(Optional.of(entity))
                .thenReturn(Optional.empty());

        assertThat(store.verify("a@example.com", OtpPurpose.REGISTRATION, NOW, "digest"::equals))
                .isEqualTo(OtpChallengeStore.VerificationResult.VERIFIED);
        assertThat(entity.getStatus()).isEqualTo(OtpStatus.VERIFIED);
        assertThat(entity.getVerifiedAt()).isEqualTo(NOW);
        assertThat(store.pendingChallenge("a@example.com", OtpPurpose.REGISTRATION)).isEmpty();
    }

    private static EmailVerificationOtpEntity challenge(Instant expiresAt) {
        return EmailVerificationOtpEntity.create(
                UUID.randomUUID(),
                expiresAt.equals(NOW) ? "b@example.com" : "a@example.com",
                OtpPurpose.REGISTRATION,
                "digest",
                expiresAt,
                5,
                NOW.minusSeconds(10),
                NOW.plusSeconds(30));
    }
}
