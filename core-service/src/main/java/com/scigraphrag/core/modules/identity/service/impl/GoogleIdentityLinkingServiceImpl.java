package com.scigraphrag.core.modules.identity.service.impl;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.identity.entity.AuthIdentityEntity;
import com.scigraphrag.core.modules.identity.entity.UserEntity;
import com.scigraphrag.core.modules.identity.enums.AuthProvider;
import com.scigraphrag.core.modules.identity.enums.UserStatus;
import com.scigraphrag.core.modules.identity.google.GoogleIdentityVerifier;
import com.scigraphrag.core.modules.identity.repository.AuthIdentityJpaRepository;
import com.scigraphrag.core.modules.identity.repository.UserJpaRepository;
import com.scigraphrag.core.modules.identity.service.AuthApplicationService;
import com.scigraphrag.core.modules.identity.service.GoogleIdentityLinkingService;
import java.time.Clock;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class GoogleIdentityLinkingServiceImpl implements GoogleIdentityLinkingService {
    private final UserJpaRepository users;
    private final AuthIdentityJpaRepository identities;
    private final GoogleIdentityVerifier verifier;
    private final AuditService audit;
    private final Clock clock;

    @Override
    @Transactional
    public AuthApplicationService.AuthenticatedUser link(UUID userId, String rawIdToken) {
        UserEntity user =
                users.findById(userId)
                        .filter(this::isActive)
                        .orElseThrow(
                                () ->
                                        new ApiException(
                                                HttpStatus.FORBIDDEN,
                                                ErrorCode.ACCESS_DENIED,
                                                "An active account is required"));
        GoogleIdentityVerifier.VerifiedGoogleIdentity google = verifier.verify(rawIdToken);
        AuthIdentityEntity existing =
                identities
                        .findByProviderAndProviderSubject(AuthProvider.GOOGLE, google.subject())
                        .orElse(null);
        if (existing != null && !existing.getUser().getId().equals(userId)) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.DUPLICATE_RESOURCE,
                    "Google identity is already linked to another account");
        }
        if (existing == null) {
            if (!user.getNormalizedEmail().equals(google.normalizedEmail())) {
                throw new ApiException(
                        HttpStatus.FORBIDDEN,
                        ErrorCode.ACCESS_DENIED,
                        "Google identity email does not match the current account");
            }
            if (identities.existsByUserIdAndProvider(userId, AuthProvider.GOOGLE)) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        ErrorCode.DUPLICATE_RESOURCE,
                        "The current account is already linked to Google");
            }
            identities.save(
                    new AuthIdentityEntity(
                            UUID.randomUUID(),
                            user,
                            AuthProvider.GOOGLE,
                            google.subject(),
                            null,
                            clock.instant()));
        }
        audit.record(
                userId,
                null,
                null,
                "GOOGLE_IDENTITY_LINKED",
                "USER",
                userId,
                "Guided Google identity linking");
        return toUser(user);
    }

    private boolean isActive(UserEntity user) {
        return user.getStatus() == UserStatus.ACTIVE && user.getSoftDeletedAt() == null;
    }

    private static AuthApplicationService.AuthenticatedUser toUser(UserEntity user) {
        return new AuthApplicationService.AuthenticatedUser(
                user.getId(),
                user.getNormalizedEmail(),
                user.getDisplayName(),
                user.getSystemRole().name(),
                user.getStatus().name(),
                user.getTokenVersion(),
                user.getCreatedAt(),
                user.getUpdatedAt());
    }
}
