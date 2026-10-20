package com.scigraphrag.core.modules.identity.security;

import com.scigraphrag.core.config.security.AuthPolicyProperties;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Bounded in-process login attempt guard; production deployments should back this with shared rate
 * limiting.
 */
@Component
@RequiredArgsConstructor
public final class AuthenticationAttemptGuard {

    private final Clock clock;
    private final AuthPolicyProperties properties;
    private final Map<String, AttemptState> attempts = new ConcurrentHashMap<>();

    public boolean allow(String normalizedIdentity, String clientFingerprint) {
        String key = key(normalizedIdentity, clientFingerprint);
        Instant now = clock.instant();
        AttemptState state = attempts.get(key);
        if (state == null
                || now.isAfter(state.windowStarted().plus(properties.loginAttemptWindow()))) {
            return true;
        }
        return state.lockedUntil() == null || now.isAfter(state.lockedUntil());
    }

    public void recordFailure(String normalizedIdentity, String clientFingerprint) {
        String key = key(normalizedIdentity, clientFingerprint);
        Instant now = clock.instant();
        attempts.compute(
                key,
                (ignored, previous) -> {
                    AttemptState current = previous;
                    if (current == null
                            || now.isAfter(
                                    current.windowStarted()
                                            .plus(properties.loginAttemptWindow()))) {
                        current = new AttemptState(now, 0, null);
                    }
                    int count = current.failures() + 1;
                    return new AttemptState(
                            current.windowStarted(),
                            count,
                            count >= properties.loginMaxAttempts()
                                    ? now.plus(properties.loginLockDuration())
                                    : null);
                });
        evictIfNecessary();
    }

    public void recordSuccess(String normalizedIdentity, String clientFingerprint) {
        attempts.remove(key(normalizedIdentity, clientFingerprint));
    }

    private void evictIfNecessary() {
        if (attempts.size() > properties.loginMaxTrackedKeys()) {
            attempts.entrySet().stream()
                    .findAny()
                    .ifPresent(entry -> attempts.remove(entry.getKey(), entry.getValue()));
        }
    }

    private static String key(String identity, String fingerprint) {
        return String.valueOf(identity) + '\u0000' + String.valueOf(fingerprint);
    }

    private record AttemptState(Instant windowStarted, int failures, Instant lockedUntil) {}
}
