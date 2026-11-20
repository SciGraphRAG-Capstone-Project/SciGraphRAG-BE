package com.scigraphrag.core.modules.identity.service.impl;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.identity.entity.UserEntity;
import com.scigraphrag.core.modules.identity.enums.UserStatus;
import com.scigraphrag.core.modules.identity.repository.UserJpaRepository;
import com.scigraphrag.core.modules.identity.service.AuthApplicationService.AuthenticatedUser;
import com.scigraphrag.core.modules.identity.service.ProfileService;
import java.time.Clock;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ProfileServiceImpl implements ProfileService {
    private final UserJpaRepository users;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public AuthenticatedUser getProfile(UUID userId) {
        return view(activeUser(userId));
    }

    @Override
    @Transactional
    public AuthenticatedUser updateProfile(UUID userId, String displayName) {
        UserEntity user = activeUser(userId);
        String normalized = displayName == null ? "" : displayName.trim();
        if (normalized.isEmpty() || normalized.length() > 100) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    ErrorCode.VALIDATION_ERROR,
                    "Display name must contain 1 to 100 characters");
        }
        user.updateDisplayName(normalized, clock.instant());
        return view(user);
    }

    private UserEntity activeUser(UUID userId) {
        UserEntity user =
                users.findById(userId)
                        .orElseThrow(
                                () ->
                                        new ApiException(
                                                HttpStatus.FORBIDDEN,
                                                ErrorCode.ACCESS_DENIED,
                                                "Account access is denied"));
        if (user.getSoftDeletedAt() != null || user.getStatus() != UserStatus.ACTIVE) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN, ErrorCode.ACCESS_DENIED, "Account access is denied");
        }
        return user;
    }

    private AuthenticatedUser view(UserEntity user) {
        return new AuthenticatedUser(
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
