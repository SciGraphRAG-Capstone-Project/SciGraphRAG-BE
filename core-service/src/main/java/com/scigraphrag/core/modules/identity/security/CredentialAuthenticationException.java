package com.scigraphrag.core.modules.identity.security;

/** Stable, deliberately generic authentication failure for all local credential failures. */
public final class CredentialAuthenticationException extends RuntimeException {

    public CredentialAuthenticationException() {
        super("Invalid credentials");
    }
}
