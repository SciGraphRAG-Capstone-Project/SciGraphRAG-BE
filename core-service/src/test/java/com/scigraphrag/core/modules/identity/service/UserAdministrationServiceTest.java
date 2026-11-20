package com.scigraphrag.core.modules.identity.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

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
    void listsOnlySoftDeletedAccountsForAdmin() {
        target.softDelete(now);
        when(users.findAllBySoftDeletedAtIsNotNull(org.mockito.ArgumentMatchers.any()))
                .thenReturn(new PageImpl<>(java.util.List.of(target), PageRequest.of(0, 20), 1));

        var result = service.listDeletedUsers(actorId, 0, 20);

        assertThat(result.items())
                .extracting(AuthApplicationService.AuthenticatedUser::id)
                .containsExactly(targetId);
        assertThat(result.page().totalElements()).isEqualTo(1);
        verify(authorization).requireAdministrator(actorId);
    }

    @Test
    void restoresSoftDeletedAccountAsSuspendedAndAudits() {
        service.softDelete(actorId, targetId);

        AuthApplicationService.AuthenticatedUser restored = service.restore(actorId, targetId);

        assertThat(restored.status()).isEqualTo("SUSPENDED");
        assertThat(target.getSoftDeletedAt()).isNull();
        assertThat(target.getTokenVersion()).isEqualTo(2);
        verify(audit)
                .record(
                        actorId,
                        null,
                        null,
                        "USER_RESTORED",
                        "USER",
                        targetId,
                        "Account restored as suspended");
    }

    @Test
    void listsActiveNonDeletedAccountsWithBoundedDeterministicPagination() {
        PageRequest expectedPage =
                PageRequest.of(1, 20, Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("id")));
        when(users.findAllBySoftDeletedAtIsNullAndStatus(UserStatus.ACTIVE, expectedPage))
                .thenReturn(new PageImpl<>(java.util.List.of(target), expectedPage, 21));

        UserAdministrationService.UserPage result =
                service.listUsers(actorId, 1, 20, UserStatus.ACTIVE);

        assertThat(result.items()).singleElement().extracting("id").isEqualTo(targetId);
        assertThat(result.page().page()).isEqualTo(1);
        assertThat(result.page().size()).isEqualTo(20);
        assertThat(result.page().totalElements()).isEqualTo(21);
        assertThat(result.page().totalPages()).isEqualTo(2);
        assertThat(result.page().first()).isFalse();
        assertThat(result.page().last()).isTrue();
        verify(authorization).requireAdministrator(actorId);
    }

    @Test
    void listsAllNonDeletedAccountStatusesWhenFilterIsAbsent() {
        PageRequest expectedPage =
                PageRequest.of(0, 20, Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("id")));
        when(users.findAllBySoftDeletedAtIsNull(expectedPage))
                .thenReturn(new PageImpl<>(java.util.List.of(target), expectedPage, 1));

        UserAdministrationService.UserPage result = service.listUsers(actorId, 0, 20, null);

        assertThat(result.items()).singleElement().extracting("status").isEqualTo("ACTIVE");
        verify(users).findAllBySoftDeletedAtIsNull(expectedPage);
    }

    @ParameterizedTest
    @CsvSource({"-1,20", "0,0", "0,101"})
    void rejectsUnboundedOrInvalidPagination(int page, int size) {
        assertThatThrownBy(() -> service.listUsers(actorId, page, size, null))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.VALIDATION_ERROR);

        assertThatThrownBy(() -> service.listDeletedUsers(actorId, page, size))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.VALIDATION_ERROR);

        verifyNoInteractions(users);
    }

    @Test
    void deniesListingBeforeRepositoryAccessWhenSystemAdministratorCheckFails() {
        Mockito.doThrow(
                        new ApiException(
                                org.springframework.http.HttpStatus.FORBIDDEN,
                                ErrorCode.ADMIN_REQUIRED,
                                "Active Administrator role is required"))
                .when(authorization)
                .requireAdministrator(actorId);

        assertThatThrownBy(() -> service.listUsers(actorId, 0, 20, null))
                .isInstanceOf(ApiException.class)
                .extracting("errorCode")
                .isEqualTo(ErrorCode.ADMIN_REQUIRED);

        verifyNoInteractions(users);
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
