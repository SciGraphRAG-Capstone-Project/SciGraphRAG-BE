package com.scigraphrag.core.modules.identity.otp;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Service;

/** Issues one-time email challenges while retaining only keyed digests. */
@Service
public final class OtpChallengeService {

    private static final Duration TTL = Duration.ofMinutes(10);
    private static final int MAX_ATTEMPTS = 5;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Clock clock;
    private final byte[] pepper;
    private final Map<ChallengeKey, StoredChallenge> challenges = new ConcurrentHashMap<>();

    public OtpChallengeService() {
        this(
                Clock.systemUTC(),
                System.getenv().getOrDefault("CORE_OTP_PEPPER", "local-test-only-otp-pepper"));
    }

    OtpChallengeService(Clock clock, String pepper) {
        if (pepper == null || pepper.isBlank()) {
            throw new IllegalArgumentException("OTP pepper must be configured");
        }
        this.clock = clock;
        this.pepper = pepper.getBytes(StandardCharsets.UTF_8);
    }

    public Challenge issue(String normalizedEmail, OtpPurpose purpose, Consumer<String> delivery) {
        String email = normalize(normalizedEmail);
        String code = "%06d".formatted(RANDOM.nextInt(1_000_000));
        Instant now = clock.instant();
        ChallengeKey key = new ChallengeKey(email, purpose);
        challenges.put(key, new StoredChallenge(digest(email, purpose, code), now.plus(TTL), 0));
        delivery.accept(code);
        return new Challenge(UUID.randomUUID(), TTL.toSeconds());
    }

    public boolean verify(String normalizedEmail, OtpPurpose purpose, String code) {
        ChallengeKey key = new ChallengeKey(normalize(normalizedEmail), purpose);
        StoredChallenge stored = challenges.get(key);
        if (stored == null || code == null || code.length() != 6) {
            return false;
        }
        Instant now = clock.instant();
        if (now.isAfter(stored.expiresAt()) || stored.attempts() >= MAX_ATTEMPTS) {
            challenges.remove(key, stored);
            return false;
        }
        byte[] actual = digest(key.email(), key.purpose(), code);
        if (!MessageDigest.isEqual(actual, stored.digest())) {
            challenges.computeIfPresent(
                    key,
                    (ignored, current) ->
                            new StoredChallenge(
                                    current.digest(), current.expiresAt(), current.attempts() + 1));
            return false;
        }
        challenges.remove(key, stored);
        return true;
    }

    public Challenge resend(String normalizedEmail, OtpPurpose purpose, Consumer<String> delivery) {
        return issue(normalizedEmail, purpose, delivery);
    }

    public Challenge resend(String normalizedEmail, OtpPurpose purpose, OtpDeliveryPort delivery) {
        return issue(normalizedEmail, purpose, delivery);
    }

    public Challenge issue(String normalizedEmail, OtpPurpose purpose, OtpDeliveryPort delivery) {
        return issue(
                normalizedEmail,
                purpose,
                code -> delivery.deliver(normalize(normalizedEmail), purpose, code));
    }

    private byte[] digest(String email, OtpPurpose purpose, String code) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(pepper, "HmacSHA256"));
            return mac.doFinal(
                    (email + "|" + purpose + "|" + code).getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("OTP digest unavailable", exception);
        }
    }

    private static String normalize(String email) {
        if (email == null || email.isBlank() || !email.contains("@")) {
            throw new IllegalArgumentException("Invalid email");
        }
        return email.trim().toLowerCase(java.util.Locale.ROOT);
    }

    public record Challenge(UUID id, long expiresInSeconds) {}

    private record ChallengeKey(String email, OtpPurpose purpose) {}

    private record StoredChallenge(byte[] digest, Instant expiresAt, int attempts) {}
}
