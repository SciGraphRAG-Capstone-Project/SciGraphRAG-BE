package com.scigraphrag.core.modules.identity.service.impl;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.authorization.service.SystemAuthorizationService;
import com.scigraphrag.core.modules.identity.entity.UserEntity;
import com.scigraphrag.core.modules.identity.enums.UserStatus;
import com.scigraphrag.core.modules.identity.refresh.RefreshSessionService;
import com.scigraphrag.core.modules.identity.repository.UserJpaRepository;
import com.scigraphrag.core.modules.identity.service.AuthApplicationService;
import com.scigraphrag.core.modules.identity.service.UserAdministrationService;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class UserAdministrationServiceImpl implements UserAdministrationService {
    private static final int MAX_PAGE_SIZE = 100;

    private final UserJpaRepository users;
    private final SystemAuthorizationService authorization;
    private final RefreshSessionService refreshSessions;
    private final AuditService audit;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public UserPage listUsers(UUID actorUserId, int page, int size, UserStatus status) {
        authorization.requireAdministrator(actorUserId);
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    ErrorCode.VALIDATION_ERROR,
                    "Page must be non-negative and size must be between 1 and 100");
        }
        PageRequest pageable =
                PageRequest.of(
                        page, size, Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("id")));
        Page<UserEntity> result =
                status == null
                        ? users.findAllBySoftDeletedAtIsNull(pageable)
                        : users.findAllBySoftDeletedAtIsNullAndStatus(status, pageable);
        List<AuthApplicationService.AuthenticatedUser> items =
                result.getContent().stream().map(UserAdministrationServiceImpl::toUser).toList();
        return new UserPage(
                items,
                new PageView(
                        result.getNumber(),
                        result.getSize(),
                        result.getTotalElements(),
                        result.getTotalPages(),
                        result.isFirst(),
                        result.isLast()));
    }

    @Override
    @Transactional(readOnly = true)
    public UserPage listDeletedUsers(UUID actorUserId, int page, int size) {
        authorization.requireAdministrator(actorUserId);
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    ErrorCode.VALIDATION_ERROR,
                    "Page must be non-negative and size must be between 1 and 100");
        }
        PageRequest pageable =
                PageRequest.of(
                        page,
                        size,
                        Sort.by(Sort.Order.desc("softDeletedAt"), Sort.Order.asc("id")));
        Page<UserEntity> result = users.findAllBySoftDeletedAtIsNotNull(pageable);
        return new UserPage(
                result.getContent().stream().map(UserAdministrationServiceImpl::toUser).toList(),
                new PageView(
                        result.getNumber(),
                        result.getSize(),
                        result.getTotalElements(),
                        result.getTotalPages(),
                        result.isFirst(),
                        result.isLast()));
    }

    @Override
    @Transactional
    public AuthApplicationService.AuthenticatedUser updateStatus(
            UUID actorUserId, UUID targetUserId, UserStatus status, String reason) {
        authorization.requireAdministrator(actorUserId);
        if (status == UserStatus.PENDING_VERIFICATION) {
            throw invalidTransition();
        }
        UserEntity target = findTarget(targetUserId);
        if (target.getSoftDeletedAt() != null) throw invalidTransition();
        Instant now = clock.instant();
        if (target.getStatus() != status) {
            target.changeStatus(status, now);
            refreshSessions.revokeUser(targetUserId, now);
        }
        audit.record(actorUserId, null, null, "USER_STATUS_UPDATED", "USER", targetUserId, reason);
        return toUser(target);
    }

    @Override
    @Transactional
    public void softDelete(UUID actorUserId, UUID targetUserId) {
        authorization.requireAdministrator(actorUserId);
        UserEntity target = findTarget(targetUserId);
        if (target.getSoftDeletedAt() != null) throw invalidTransition();
        Instant now = clock.instant();
        target.softDelete(now);
        refreshSessions.revokeUser(targetUserId, now);
        audit.record(
                actorUserId,
                null,
                null,
                "USER_SOFT_DELETED",
                "USER",
                targetUserId,
                "Account soft-deleted");
    }

    @Override
    @Transactional
    public AuthApplicationService.AuthenticatedUser restore(UUID actorUserId, UUID targetUserId) {
        authorization.requireAdministrator(actorUserId);
        UserEntity target = findTarget(targetUserId);
        if (target.getSoftDeletedAt() == null) throw invalidTransition();
        Instant now = clock.instant();
        target.restore(now);
        audit.record(
                actorUserId,
                null,
                null,
                "USER_RESTORED",
                "USER",
                targetUserId,
                "Account restored as suspended");
        return toUser(target);
    }

    private UserEntity findTarget(UUID targetUserId) {
        return users.findById(targetUserId)
                .orElseThrow(
                        () ->
                                new ApiException(
                                        HttpStatus.NOT_FOUND,
                                        ErrorCode.RESOURCE_NOT_FOUND,
                                        "User not found"));
    }

    private static ApiException invalidTransition() {
        return new ApiException(
                HttpStatus.CONFLICT,
                ErrorCode.INVALID_STATE_TRANSITION,
                "The requested account transition is not allowed");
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
