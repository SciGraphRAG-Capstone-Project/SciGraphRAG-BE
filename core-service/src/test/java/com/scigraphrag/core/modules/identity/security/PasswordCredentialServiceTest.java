package com.scigraphrag.core.modules.identity.security;

import static com.scigraphrag.core.support.SecurityTestProperties.authPolicy;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;

class PasswordCredentialServiceTest {

    private final PasswordCredentialService service =
            new PasswordCredentialService(Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8());

    @Test
    void encodesWithAdaptiveHashAndNeverMatchesDifferentPassword() {
        String encoded = service.encode("correct horse battery staple");

        assertThat(encoded).startsWith("$argon2");
        assertThat(service.matches("correct horse battery staple", encoded)).isTrue();
        assertThat(service.matches("wrong password", encoded)).isFalse();
    }

    @Test
    void rejectsShortPasswordBeforeHashing() {
        assertThatThrownBy(() -> service.encode("short7!"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(service.encode("eight888")).startsWith("$argon2");
    }

    @Test
    void missingIdentityAndWrongPasswordShareGenericFailure() {
        LocalCredentialAuthenticator authenticator =
                new LocalCredentialAuthenticator(
                        service,
                        new AuthenticationAttemptGuard(java.time.Clock.systemUTC(), authPolicy()));
        String hash = service.encode("correct horse battery staple");

        assertThatThrownBy(
                        () ->
                                authenticator.authenticate(
                                        "missing@example.test",
                                        "client",
                                        "wrong password",
                                        ignored -> Optional.empty()))
                .isExactlyInstanceOf(CredentialAuthenticationException.class)
                .hasMessage("Invalid credentials");
        assertThatThrownBy(
                        () ->
                                authenticator.authenticate(
                                        "known@example.test",
                                        "client",
                                        "wrong password",
                                        ignored ->
                                                Optional.of(
                                                        new LocalCredentialAuthenticator
                                                                .CredentialRecord<>(
                                                                "subject", hash))))
                .isExactlyInstanceOf(CredentialAuthenticationException.class)
                .hasMessage("Invalid credentials");
    }

    @Test
    void rejectsNullOrBlankEncodedValues() {
        assertThat(service.matches(null, "hash")).isFalse();
        assertThat(service.matches("password password", null)).isFalse();
        assertThat(service.matches("password password", " ")).isFalse();
    }

    @Test
    void authenticatesKnownSubject() {
        LocalCredentialAuthenticator authenticator =
                new LocalCredentialAuthenticator(
                        service,
                        new AuthenticationAttemptGuard(java.time.Clock.systemUTC(), authPolicy()));
        String hash = service.encode("correct horse battery staple");
        String subject =
                authenticator.authenticate(
                        "known@example.test",
                        "client",
                        "correct horse battery staple",
                        ignored ->
                                Optional.of(
                                        new LocalCredentialAuthenticator.CredentialRecord<>(
                                                "subject", hash)));
        assertThat(subject).isEqualTo("subject");
    }
}
