package com.scigraphrag.core.modules.identity.security;

import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/** Owns password hashing and comparison; raw passwords never cross this boundary. */
@Service
@RequiredArgsConstructor
public final class PasswordCredentialService {

    private final PasswordEncoder passwordEncoder;
    private volatile String dummyHash;

    public String encode(CharSequence rawPassword) {
        requirePassword(rawPassword);
        return passwordEncoder.encode(rawPassword);
    }

    public boolean matches(CharSequence rawPassword, String encodedPassword) {
        if (rawPassword == null || encodedPassword == null || encodedPassword.isBlank()) {
            return false;
        }
        return passwordEncoder.matches(rawPassword, encodedPassword);
    }

    String dummyHash() {
        String cached = dummyHash;
        if (cached != null) return cached;
        synchronized (this) {
            if (dummyHash == null) {
                dummyHash = passwordEncoder.encode("dummy-password-for-timing-only");
            }
            return dummyHash;
        }
    }

    private static void requirePassword(CharSequence rawPassword) {
        if (rawPassword == null || rawPassword.length() < 12) {
            throw new IllegalArgumentException("Password does not meet minimum policy");
        }
    }
}
