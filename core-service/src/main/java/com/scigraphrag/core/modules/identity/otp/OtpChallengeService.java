package com.scigraphrag.core.modules.identity.otp;

import com.scigraphrag.core.config.security.AuthPolicyProperties;
import com.scigraphrag.core.config.security.CoreSecurityProperties;
import com.scigraphrag.core.modules.identity.entity.EmailVerificationOtpEntity;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Issues durable one-time email challenges while retaining only keyed digests. */
@Service
@RequiredArgsConstructor
public final class OtpChallengeService {
    private static final SecureRandom RANDOM = new SecureRandom();

    private final OtpChallengeStore store;
    private final Clock clock;
    private final CoreSecurityProperties securityProperties;
    private final AuthPolicyProperties policyProperties;

    public Challenge issue(String normalizedEmail, OtpPurpose purpose, OtpDeliveryPort delivery) {
        String email = normalize(normalizedEmail);
        String code = "%06d".formatted(RANDOM.nextInt(1_000_000));
        Instant now = clock.instant();
        UUID id = UUID.randomUUID();
        Instant expiresAt = now.plus(policyProperties.otpLifetime());
        Instant resendAt = now.plus(policyProperties.otpResendCooldown());
        store.replace(
                EmailVerificationOtpEntity.create(
                        id,
                        email,
                        purpose,
                        digest(email, purpose, code),
                        expiresAt,
                        policyProperties.otpMaxAttempts(),
                        now,
                        resendAt));
        deliverAfterCommit(delivery, email, purpose, code);
        return new Challenge(id, mask(email), purpose, expiresAt, resendAt);
    }

    public Challenge resend(String normalizedEmail, OtpPurpose purpose, OtpDeliveryPort delivery) {
        String email = normalize(normalizedEmail);
        Instant now = clock.instant();
        Optional<OtpChallengeStore.PendingChallenge> pending =
                store.pendingChallenge(email, purpose);
        if (pending.isPresent() && pending.orElseThrow().resendAvailableAt().isAfter(now)) {
            OtpChallengeStore.PendingChallenge current = pending.orElseThrow();
            return new Challenge(
                    current.id(),
                    mask(email),
                    purpose,
                    current.expiresAt(),
                    current.resendAvailableAt());
        }
        return issue(email, purpose, delivery);
    }

    public boolean verify(String normalizedEmail, OtpPurpose purpose, String code) {
        String email = normalize(normalizedEmail);
        if (code == null || !code.matches("\\d{6}")) return false;
        byte[] actual = digestBytes(email, purpose, code);
        return store.verify(
                        email,
                        purpose,
                        clock.instant(),
                        expected ->
                                MessageDigest.isEqual(
                                        actual, Base64.getUrlDecoder().decode(expected)))
                == OtpChallengeStore.VerificationResult.VERIFIED;
    }

    private String digest(String email, OtpPurpose purpose, String code) {
        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(digestBytes(email, purpose, code));
    }

    private byte[] digestBytes(String email, OtpPurpose purpose, String code) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(
                    new SecretKeySpec(
                            securityProperties.otpPepper().getBytes(StandardCharsets.UTF_8),
                            "HmacSHA256"));
            return mac.doFinal(
                    (email + "|" + purpose + "|" + code).getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("OTP digest unavailable", exception);
        }
    }

    private static void deliverAfterCommit(
            OtpDeliveryPort delivery, String email, OtpPurpose purpose, String code) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            delivery.deliver(email, purpose, code);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        delivery.deliver(email, purpose, code);
                    }
                });
    }

    private static String normalize(String email) {
        if (email == null || email.isBlank() || !email.contains("@")) {
            throw new IllegalArgumentException("Invalid email");
        }
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private static String mask(String email) {
        int at = email.indexOf('@');
        String local = email.substring(0, at);
        return local.substring(0, 1) + "***" + email.substring(at);
    }

    public record Challenge(
            UUID id,
            String emailMasked,
            OtpPurpose purpose,
            Instant expiresAt,
            Instant resendAvailableAt) {}
}
