package com.scigraphrag.core.modules.identity.security;

import java.util.Optional;
import java.util.function.Function;
import org.springframework.stereotype.Service;

/** Performs constant-shape local credential verification without account enumeration. */
@Service
public final class LocalCredentialAuthenticator {

    private final PasswordCredentialService passwords;
    private final AuthenticationAttemptGuard attempts;
    private final String dummyHash;

    public LocalCredentialAuthenticator(
            PasswordCredentialService passwords, AuthenticationAttemptGuard attempts) {
        this.passwords = passwords;
        this.attempts = attempts;
        this.dummyHash = passwords.encode("dummy-password-for-timing-only");
    }

    public <T> T authenticate(
            String normalizedIdentity,
            String clientFingerprint,
            CharSequence rawPassword,
            Function<String, Optional<CredentialRecord<T>>> lookup) {
        boolean allowed = attempts.allow(normalizedIdentity, clientFingerprint);
        Optional<CredentialRecord<T>> candidate = lookup.apply(normalizedIdentity);
        String encoded = candidate.map(CredentialRecord::encodedPassword).orElse(dummyHash);
        boolean matches = rawPassword != null && passwords.matches(rawPassword, encoded);
        if (!allowed || candidate.isEmpty() || !matches) {
            attempts.recordFailure(normalizedIdentity, clientFingerprint);
            throw new CredentialAuthenticationException();
        }
        attempts.recordSuccess(normalizedIdentity, clientFingerprint);
        return candidate.orElseThrow().subject();
    }

    public record CredentialRecord<T>(T subject, String encodedPassword) {}
}
