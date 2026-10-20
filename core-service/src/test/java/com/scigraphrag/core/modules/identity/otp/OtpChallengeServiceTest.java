package com.scigraphrag.core.modules.identity.otp;

import static com.scigraphrag.core.support.SecurityTestProperties.authPolicy;
import static com.scigraphrag.core.support.SecurityTestProperties.security;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.scigraphrag.core.modules.identity.entity.EmailVerificationOtpEntity;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class OtpChallengeServiceTest {
    private final Instant now = Instant.parse("2026-10-18T00:00:00Z");
    private OtpChallengeStore store;
    private OtpChallengeService service;

    @BeforeEach
    void setUp() {
        store = mock(OtpChallengeStore.class);
        service =
                new OtpChallengeService(
                        store, Clock.fixed(now, ZoneOffset.UTC), security(), authPolicy());
    }

    @Test
    void persistsOnlyDigestAndAcceptsMatchingCode() {
        AtomicReference<String> delivered = new AtomicReference<>();
        OtpDeliveryPort delivery = (email, purpose, code) -> delivered.set(code);
        OtpChallengeService.Challenge result =
                service.issue("User@Example.test", OtpPurpose.REGISTRATION, delivery);

        ArgumentCaptor<EmailVerificationOtpEntity> saved =
                ArgumentCaptor.forClass(EmailVerificationOtpEntity.class);
        verify(store).replace(saved.capture());
        assertThat(delivered.get()).matches("\\d{6}");
        assertThat(saved.getValue().getOtpHash()).doesNotContain(delivered.get());
        assertThat(result.emailMasked()).isEqualTo("u***@example.test");

        when(store.verify(eq("user@example.test"), eq(OtpPurpose.REGISTRATION), eq(now), any()))
                .thenAnswer(
                        invocation -> {
                            java.util.function.Predicate<String> matches =
                                    invocation.getArgument(3);
                            return matches.test(saved.getValue().getOtpHash())
                                    ? OtpChallengeStore.VerificationResult.VERIFIED
                                    : OtpChallengeStore.VerificationResult.REJECTED;
                        });
        assertThat(service.verify("user@example.test", OtpPurpose.REGISTRATION, delivered.get()))
                .isTrue();
    }

    @Test
    void enforcesResendCooldownAndRejectsMalformedInput() {
        UUID challengeId = UUID.randomUUID();
        when(store.pendingChallenge("user@example.test", OtpPurpose.REGISTRATION))
                .thenReturn(
                        Optional.of(
                                new OtpChallengeStore.PendingChallenge(
                                        challengeId, now.plusSeconds(600), now.plusSeconds(30))));
        var challenge =
                service.resend(
                        "user@example.test",
                        OtpPurpose.REGISTRATION,
                        (email, purpose, code) -> fail("cooldown must suppress delivery"));
        assertThat(challenge.id()).isEqualTo(challengeId);
        assertThat(challenge.resendAvailableAt()).isEqualTo(now.plusSeconds(30));
        assertThat(service.verify("user@example.test", OtpPurpose.LOGIN, "bad")).isFalse();
        assertThatThrownBy(
                        () ->
                                service.issue(
                                        "not-an-email",
                                        OtpPurpose.LOGIN,
                                        (email, purpose, code) -> {}))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
