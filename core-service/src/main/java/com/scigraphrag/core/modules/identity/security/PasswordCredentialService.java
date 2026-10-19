package com.scigraphrag.core.modules.identity.security;

import java.util.Objects;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/** Owns password hashing and comparison; raw passwords never cross this boundary. */
@Service
public final class PasswordCredentialService {

    private final PasswordEncoder passwordEncoder;

    public PasswordCredentialService() {
        this(Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8());
    }

    PasswordCredentialService(PasswordEncoder passwordEncoder) {
        this.passwordEncoder = Objects.requireNonNull(passwordEncoder, "passwordEncoder");
    }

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

    private static void requirePassword(CharSequence rawPassword) {
        if (rawPassword == null || rawPassword.length() < 12) {
            throw new IllegalArgumentException("Password does not meet minimum policy");
        }
    }
}
