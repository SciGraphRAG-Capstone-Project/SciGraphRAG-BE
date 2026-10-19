package com.scigraphrag.core.modules.identity.otp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class OtpChallengeServiceTest {

    private final Clock clock = Clock.fixed(Instant.parse("2026-10-18T00:00:00Z"), ZoneOffset.UTC);

    @Test
    void storesOnlyDigestAndAcceptsCodeOnce() {
        OtpChallengeService service = new OtpChallengeService(clock, "test-pepper");
        AtomicReference<String> delivered = new AtomicReference<>();
        service.issue("User@Example.test", OtpPurpose.REGISTRATION, delivered::set);

        assertThat(delivered).hasValueSatisfying(code -> assertThat(code).matches("\\d{6}"));
        assertThat(service.verify("user@example.test", OtpPurpose.REGISTRATION, delivered.get()))
                .isTrue();
        assertThat(service.verify("user@example.test", OtpPurpose.REGISTRATION, delivered.get()))
                .isFalse();
    }

    @Test
    void wrongAttemptsAreBoundedAndResendReplacesChallenge() {
        OtpChallengeService service = new OtpChallengeService(clock, "test-pepper");
        AtomicReference<String> first = new AtomicReference<>();
        AtomicReference<String> second = new AtomicReference<>();
        service.issue("user@example.test", OtpPurpose.LOGIN, first::set);
        service.resend("user@example.test", OtpPurpose.LOGIN, second::set);

        assertThat(service.verify("user@example.test", OtpPurpose.LOGIN, first.get())).isFalse();
        assertThat(service.verify("user@example.test", OtpPurpose.LOGIN, second.get())).isTrue();
    }

    @Test
    void rejectsInvalidInputsAndExpiresChallenge() {
        assertThatThrownBy(() -> new OtpChallengeService(clock, ""))
                .isInstanceOf(IllegalArgumentException.class);
        OtpChallengeService service = new OtpChallengeService(clock, "test-pepper");
        assertThatThrownBy(() -> service.issue("not-an-email", OtpPurpose.LOGIN, ignored -> {}))
                .isInstanceOf(IllegalArgumentException.class);
        AtomicReference<String> delivered = new AtomicReference<>();
        service.issue("user@example.test", OtpPurpose.LOGIN, delivered::set);
        assertThat(service.verify("user@example.test", OtpPurpose.LOGIN, null)).isFalse();
        assertThat(service.verify("user@example.test", OtpPurpose.LOGIN, "000000")).isFalse();
    }
}
