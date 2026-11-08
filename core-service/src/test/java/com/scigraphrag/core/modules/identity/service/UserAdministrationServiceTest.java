package com.scigraphrag.core.modules.identity.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.authorization.service.SystemAuthorizationService;
import com.scigraphrag.core.modules.identity.entity.UserEntity;
import com.scigraphrag.core.modules.identity.enums.UserStatus;
import com.scigraphrag.core.modules.identity.enums.UserSystemRole;
import com.scigraphrag.core.modules.identity.refresh.RefreshSessionService;
import com.scigraphrag.core.modules.identity.repository.UserJpaRepository;
import com.scigraphrag.core.modules.identity.service.impl.UserAdministrationServiceImpl;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

class UserAdministrationServiceTest {
    private final Instant now = Instant.parse("2026-11-08T00:00:00Z");
    private final UUID actorId = UUID.randomUUID();
    private final UUID targetId = UUID.randomUUID();
    private UserJpaRepository users;
    private SystemAuthorizationService authorization;
    private RefreshSessionService refreshSessions;
    private AuditService audit;
    private UserAdministrationService service;
    private UserEntity target;

    @BeforeEach
    void setUp() {
        users = Mockito.mock(UserJpaRepository.class);
        authorization = Mockito.mock(SystemAuthorizationService.class);
        refreshSessions = Mockito.mock(RefreshSessionService.class);
        audit = Mockito.mock(AuditService.class);
        service =
                new UserAdministrationServiceImpl(
                        users,
                        authorization,
                        refreshSessions,
                        audit,
                        Clock.fixed(now, ZoneOffset.UTC));
        target =
                UserEntity.create(
                        targetId,
                        "researcher@example.com",
                        "Researcher",
                        UserSystemRole.RESEARCHER,
                        UserStatus.ACTIVE,
                        now.minusSeconds(60));
        when(users.findById(targetId)).thenReturn(Optional.of(target));
    }

    @Test
    void suspendsAccountRevokesSessionsAndAuditsWithoutTouchingMembership() {
        AuthApplicationService.AuthenticatedUser updated =
                service.updateStatus(actorId, targetId, UserStatus.SUSPENDED, "security review");

        assertThat(updated.status()).isEqualTo("SUSPENDED");
        assertThat(updated.tokenVersion()).isEqualTo(1);
        verify(authorization).requireAdministrator(actorId);
        verify(refreshSessions).revokeUser(eq(targetId), eq(now));
        verify(audit)
                .record(
                        actorId,
                        null,
                        null,
                        "USER_STATUS_UPDATED",
                        "USER",
                        targetId,
                        "security review");
    }

    @Test
    void softDeleteRevokesSessionsAndIsSeparateFromAccountStatus() {
        service.softDelete(actorId, targetId);

        assertThat(target.getStatus()).isEqualTo(UserStatus.ACTIVE);
        assertThat(target.getSoftDeletedAt()).isEqualTo(now);
        assertThat(target.getTokenVersion()).isEqualTo(1);
        verify(refreshSessions).revokeUser(eq(targetId), eq(now));
        verify(audit)
                .record(
                        actorId,
                        null,
                        null,
                        "USER_SOFT_DELETED",
                        "USER",
                        targetId,
                        "Account soft-deleted");
    }

    @Test
    void rejectsPendingTransitionAndMissingAdministratorBeforeMutation() {
        assertThatThrownBy(
                        () ->
                                service.updateStatus(
                                        actorId, targetId, UserStatus.PENDING_VERIFICATION, "bad"))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.INVALID_STATE_TRANSITION);
        Mockito.doThrow(
                        new ApiException(
                                org.springframework.http.HttpStatus.FORBIDDEN,
                                ErrorCode.ADMIN_REQUIRED,
                                "Active Administrator role is required"))
                .when(authorization)
                .requireAdministrator(actorId);
        assertThatThrownBy(() -> service.softDelete(actorId, targetId))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.ADMIN_REQUIRED);
    }
}
