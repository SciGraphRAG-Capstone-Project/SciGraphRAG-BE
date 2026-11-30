package com.scigraphrag.core.modules.identity.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.identity.entity.AuthIdentityEntity;
import com.scigraphrag.core.modules.identity.entity.UserEntity;
import com.scigraphrag.core.modules.identity.enums.AuthProvider;
import com.scigraphrag.core.modules.identity.enums.UserStatus;
import com.scigraphrag.core.modules.identity.enums.UserSystemRole;
import com.scigraphrag.core.modules.identity.google.GoogleIdentityVerifier;
import com.scigraphrag.core.modules.identity.repository.AuthIdentityJpaRepository;
import com.scigraphrag.core.modules.identity.repository.UserJpaRepository;
import com.scigraphrag.core.modules.identity.service.impl.GoogleIdentityLinkingServiceImpl;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class GoogleIdentityLinkingServiceTest {
    private final Instant now = Instant.parse("2026-11-08T00:00:00Z");
    private final UUID userId = UUID.randomUUID();
    private UserJpaRepository users;
    private AuthIdentityJpaRepository identities;
    private GoogleIdentityVerifier verifier;
    private AuditService audit;
    private GoogleIdentityLinkingService service;
    private UserEntity user;

    @BeforeEach
    void setUp() {
        users = Mockito.mock(UserJpaRepository.class);
        identities = Mockito.mock(AuthIdentityJpaRepository.class);
        verifier = Mockito.mock(GoogleIdentityVerifier.class);
        audit = Mockito.mock(AuditService.class);
        service =
                new GoogleIdentityLinkingServiceImpl(
                        users, identities, verifier, audit, Clock.fixed(now, ZoneOffset.UTC));
        user =
                UserEntity.create(
                        userId,
                        "a@example.com",
                        "A",
                        UserSystemRole.RESEARCHER,
                        UserStatus.ACTIVE,
                        now.minusSeconds(60));
        when(users.findById(userId)).thenReturn(Optional.of(user));
    }

    @Test
    void linksOnlyMatchingVerifiedGoogleIdentityAndIsIdempotent() {
        GoogleIdentityVerifier.VerifiedGoogleIdentity verified =
                new GoogleIdentityVerifier.VerifiedGoogleIdentity(
                        "google-subject", "a@example.com");
        when(verifier.verify("id-token")).thenReturn(verified);
        when(identities.findByProviderAndProviderSubject(AuthProvider.GOOGLE, "google-subject"))
                .thenReturn(Optional.empty());

        assertThat(service.link(userId, "id-token").email()).isEqualTo("a@example.com");
        verify(identities).save(any(AuthIdentityEntity.class));
        verify(audit)
                .record(
                        eq(userId),
                        eq(null),
                        eq(null),
                        eq("GOOGLE_IDENTITY_LINKED"),
                        eq("USER"),
                        eq(userId),
                        eq("Guided Google identity linking"));

        AuthIdentityEntity linked =
                new AuthIdentityEntity(
                        UUID.randomUUID(), user, AuthProvider.GOOGLE, "google-subject", null, now);
        when(identities.findByProviderAndProviderSubject(AuthProvider.GOOGLE, "google-subject"))
                .thenReturn(Optional.of(linked));
        service.link(userId, "id-token");
    }

    @Test
    void rejectsEmailMismatchAndIdentityOwnedByAnotherAccount() {
        when(verifier.verify("id-token"))
                .thenReturn(
                        new GoogleIdentityVerifier.VerifiedGoogleIdentity(
                                "google-subject", "other@example.com"));
        when(identities.findByProviderAndProviderSubject(AuthProvider.GOOGLE, "google-subject"))
                .thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.link(userId, "id-token"))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.ACCESS_DENIED);

        UserEntity other =
                UserEntity.create(
                        UUID.randomUUID(),
                        "other@example.com",
                        "Other",
                        UserSystemRole.RESEARCHER,
                        UserStatus.ACTIVE,
                        now);
        when(verifier.verify("owned-token"))
                .thenReturn(
                        new GoogleIdentityVerifier.VerifiedGoogleIdentity(
                                "owned-subject", "a@example.com"));
        when(identities.findByProviderAndProviderSubject(AuthProvider.GOOGLE, "owned-subject"))
                .thenReturn(
                        Optional.of(
                                new AuthIdentityEntity(
                                        UUID.randomUUID(),
                                        other,
                                        AuthProvider.GOOGLE,
                                        "owned-subject",
                                        null,
                                        now)));
        assertThatThrownBy(() -> service.link(userId, "owned-token"))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.DUPLICATE_RESOURCE);
    }

    @Test
    void rejectsASecondGoogleIdentityForTheSameAccount() {
        when(verifier.verify("second-token"))
                .thenReturn(
                        new GoogleIdentityVerifier.VerifiedGoogleIdentity(
                                "second-subject", "a@example.com"));
        when(identities.findByProviderAndProviderSubject(AuthProvider.GOOGLE, "second-subject"))
                .thenReturn(Optional.empty());
        when(identities.existsByUserIdAndProvider(userId, AuthProvider.GOOGLE)).thenReturn(true);

        assertThatThrownBy(() -> service.link(userId, "second-token"))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.DUPLICATE_RESOURCE);
    }
}
