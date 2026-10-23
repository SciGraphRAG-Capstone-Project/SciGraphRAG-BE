package com.scigraphrag.core.modules.project.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.config.project.ProjectInvitationProperties;
import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.authorization.enums.PermissionEffect;
import com.scigraphrag.core.modules.authorization.service.ProjectPermissionService;
import com.scigraphrag.core.modules.identity.enums.UserStatus;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import com.scigraphrag.core.modules.messaging.outbox.TransactionalEventStore;
import com.scigraphrag.core.modules.project.entity.ProjectEntity;
import com.scigraphrag.core.modules.project.entity.ProjectInvitationEntity;
import com.scigraphrag.core.modules.project.entity.ProjectMemberEntity;
import com.scigraphrag.core.modules.project.enums.*;
import com.scigraphrag.core.modules.project.repository.*;
import com.scigraphrag.core.modules.project.service.impl.InvitationServiceImpl;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class InvitationServiceTest {
    private static final String PEPPER = "unit-test-invitation-token-pepper-32-bytes";
    private final Instant now = Instant.parse("2026-10-22T00:00:00Z");
    private final UUID ownerUserId = UUID.randomUUID();
    private final UUID inviteeUserId = UUID.randomUUID();
    private final UUID projectId = UUID.randomUUID();
    private final ProjectInvitationJpaRepository invitations =
            mock(ProjectInvitationJpaRepository.class);
    private final ProjectMemberJpaRepository members = mock(ProjectMemberJpaRepository.class);
    private final ProjectJpaRepository projects = mock(ProjectJpaRepository.class);
    private final IdentityDirectoryService identities = mock(IdentityDirectoryService.class);
    private final ProjectPermissionService permissions = mock(ProjectPermissionService.class);
    private final AuditService audit = mock(AuditService.class);
    private final TransactionalEventStore events = mock(TransactionalEventStore.class);
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private InvitationService service;
    private ProjectMemberEntity owner;

    @BeforeEach
    void setUp() {
        owner =
                ProjectMemberEntity.create(
                        UUID.randomUUID(), projectId, ownerUserId, ProjectRole.OWNER, now);
        service =
                new InvitationServiceImpl(
                        invitations,
                        members,
                        projects,
                        identities,
                        permissions,
                        audit,
                        events,
                        new ProjectInvitationProperties(Duration.ofDays(7), PEPPER),
                        objectMapper,
                        Clock.fixed(now, ZoneOffset.UTC));
        when(members.findByProjectIdAndUserIdAndStatus(projectId, ownerUserId, MemberStatus.ACTIVE))
                .thenReturn(Optional.of(owner));
        when(permissions.allows(owner.getId(), ProjectRole.OWNER, "PROJECT_MEMBER_MANAGE"))
                .thenReturn(true);
        when(projects.findForUpdate(projectId))
                .thenReturn(
                        Optional.of(
                                ProjectEntity.create(
                                        projectId, "Project", null, ownerUserId, now)));
        when(identities.findByNormalizedEmail("invitee@gmail.com"))
                .thenReturn(
                        Optional.of(
                                new IdentityDirectoryService.UserAccount(
                                        inviteeUserId,
                                        "invitee@gmail.com",
                                        "Invitee",
                                        UserStatus.ACTIVE)));
        when(invitations.save(any())).thenAnswer(call -> call.getArgument(0));
        when(members.save(any())).thenAnswer(call -> call.getArgument(0));
    }

    @Test
    void createsOpaqueExpiringInvitationAndReturnsSameResultForIdempotentRetry() {
        InvitationService.InvitationDraft draft = draft();

        InvitationService.IssuedInvitation first =
                service.create(ownerUserId, projectId, "invite-key", draft);
        when(invitations.findById(first.invitation().id()))
                .thenReturn(Optional.of(invitation(first, InvitationStatus.PENDING)));
        InvitationService.IssuedInvitation retry =
                service.create(ownerUserId, projectId, "invite-key", draft);

        assertThat(first.rawToken()).hasSizeGreaterThanOrEqualTo(32).doesNotContain("invitee");
        assertThat(first.invitation().expiresAt()).isEqualTo(now.plus(Duration.ofDays(7)));
        assertThat(retry).isEqualTo(first);
        verify(invitations, times(1)).save(any());
        verify(audit, times(1))
                .record(
                        eq(ownerUserId),
                        eq(owner.getId()),
                        eq(projectId),
                        eq("PROJECT_INVITATION_CREATED"),
                        eq("PROJECT_INVITATION"),
                        any(),
                        isNull());
        verify(events, times(1)).append(any(), any(), eq("project.invitation.created"), any());
    }

    @Test
    void preventsChangedIdempotentRequestAndDuplicatePendingInvitation() {
        InvitationService.IssuedInvitation first =
                service.create(ownerUserId, projectId, "same-key", draft());
        when(invitations.findById(first.invitation().id()))
                .thenReturn(Optional.of(invitation(first, InvitationStatus.PENDING)));

        assertThatThrownBy(
                        () ->
                                service.create(
                                        ownerUserId,
                                        projectId,
                                        "same-key",
                                        new InvitationService.InvitationDraft(
                                                "invitee@gmail.com",
                                                ProjectRole.CURATOR,
                                                List.of())))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("Idempotency key");

        when(invitations.findById(any())).thenReturn(Optional.empty());
        when(invitations.existsByProjectIdAndInviteeUserIdAndStatus(
                        projectId, inviteeUserId, InvitationStatus.PENDING))
                .thenReturn(true);
        assertThatThrownBy(() -> service.create(ownerUserId, projectId, "other-key", draft()))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("active invitation");
    }

    @Test
    void deniesUnauthorizedInvalidOrAlreadyMemberInvitations() {
        when(members.findByProjectIdAndUserIdAndStatus(projectId, ownerUserId, MemberStatus.ACTIVE))
                .thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.create(ownerUserId, projectId, "key-a", draft()))
                .hasMessage("Active Project membership is required");

        when(members.findByProjectIdAndUserIdAndStatus(projectId, ownerUserId, MemberStatus.ACTIVE))
                .thenReturn(Optional.of(owner));
        assertThatThrownBy(
                        () ->
                                service.create(
                                        ownerUserId,
                                        projectId,
                                        "key-b",
                                        new InvitationService.InvitationDraft(
                                                "person@example.com",
                                                ProjectRole.RESEARCHER,
                                                List.of())))
                .hasMessageContaining("Gmail");

        when(members.findByProjectIdAndUserIdAndStatus(
                        projectId, inviteeUserId, MemberStatus.ACTIVE))
                .thenReturn(
                        Optional.of(
                                ProjectMemberEntity.create(
                                        UUID.randomUUID(),
                                        projectId,
                                        inviteeUserId,
                                        ProjectRole.RESEARCHER,
                                        now)));
        assertThatThrownBy(() -> service.create(ownerUserId, projectId, "key-c", draft()))
                .hasMessageContaining("already an active");
    }

    @Test
    void acceptsExactlyOnceForIntendedActiveAccountAndAppliesOverrides() {
        InvitationService.IssuedInvitation issued =
                service.create(ownerUserId, projectId, "accept-key", draft());
        ProjectInvitationEntity entity = invitation(issued, InvitationStatus.PENDING);
        when(invitations.findByTokenHashForUpdate(entity.getInvitationTokenHash()))
                .thenReturn(Optional.of(entity));
        when(projects.findByIdAndStatus(projectId, ProjectStatus.ACTIVE))
                .thenReturn(
                        Optional.of(
                                ProjectEntity.create(
                                        projectId, "Project", null, ownerUserId, now)));
        when(identities.findById(inviteeUserId))
                .thenReturn(
                        Optional.of(
                                new IdentityDirectoryService.UserAccount(
                                        inviteeUserId,
                                        "invitee@gmail.com",
                                        "Invitee",
                                        UserStatus.ACTIVE)));
        when(permissions.resolve(any(), eq(ProjectRole.RESEARCHER)))
                .thenReturn(List.of("PAPER_VIEW"));

        ProjectService.MembershipView membership = service.accept(inviteeUserId, issued.rawToken());

        assertThat(membership.userId()).isEqualTo(inviteeUserId);
        assertThat(entity.getStatus()).isEqualTo(InvitationStatus.ACCEPTED);
        verify(permissions)
                .applyInitialOverrides(eq(membership.id()), eq(owner.getId()), anyList(), eq(now));
        assertThatThrownBy(() -> service.accept(inviteeUserId, issued.rawToken()))
                .isInstanceOf(ApiException.class)
                .hasMessage("Invitation is not claimable");
        verify(members, times(1)).save(any());
    }

    @Test
    void rejectsWrongUserExpiredClaimAndSupportsRejectAndWithdraw() {
        InvitationService.IssuedInvitation issued =
                service.create(ownerUserId, projectId, "state-key", draft());
        ProjectInvitationEntity pending = invitation(issued, InvitationStatus.PENDING);
        when(invitations.findByTokenHashForUpdate(pending.getInvitationTokenHash()))
                .thenReturn(Optional.of(pending));
        assertThatThrownBy(() -> service.accept(UUID.randomUUID(), issued.rawToken()))
                .hasMessageContaining("does not belong");

        service.reject(inviteeUserId, issued.rawToken());
        assertThat(pending.getStatus()).isEqualTo(InvitationStatus.REJECTED);
        verify(events).append(any(), eq(pending.getId()), eq("project.invitation.rejected"), any());

        ProjectInvitationEntity withdrawable = invitation(issued, InvitationStatus.PENDING);
        when(invitations.findByIdAndProjectIdForUpdate(withdrawable.getId(), projectId))
                .thenReturn(Optional.of(withdrawable));
        assertThat(service.withdraw(ownerUserId, projectId, withdrawable.getId()).status())
                .isEqualTo(InvitationStatus.WITHDRAWN);

        ProjectInvitationEntity expired =
                ProjectInvitationEntity.create(
                        UUID.randomUUID(),
                        projectId,
                        inviteeUserId,
                        owner.getId(),
                        "invitee@gmail.com",
                        ProjectRole.RESEARCHER,
                        objectMapper.createArrayNode(),
                        "expired-hash",
                        now.minusSeconds(1),
                        now.minus(Duration.ofDays(8)));
        when(invitations.findByTokenHashForUpdate(anyString())).thenReturn(Optional.of(expired));
        assertThatThrownBy(() -> service.accept(inviteeUserId, "x".repeat(32)))
                .hasMessage("Invitation is not claimable");
        assertThat(expired.getStatus()).isEqualTo(InvitationStatus.EXPIRED);
    }

    private InvitationService.InvitationDraft draft() {
        return new InvitationService.InvitationDraft(
                " Invitee@GMAIL.com ",
                ProjectRole.RESEARCHER,
                List.of(
                        new InvitationService.OverrideDraft(
                                "PAPER_VIEW", PermissionEffect.ALLOW, "Initial access")));
    }

    private ProjectInvitationEntity invitation(
            InvitationService.IssuedInvitation issued, InvitationStatus status) {
        ProjectInvitationEntity entity =
                ProjectInvitationEntity.create(
                        issued.invitation().id(),
                        projectId,
                        inviteeUserId,
                        owner.getId(),
                        issued.invitation().email(),
                        issued.invitation().role(),
                        objectMapper.valueToTree(
                                issued.invitation().requestedPermissionOverrides()),
                        sha256(issued.rawToken()),
                        issued.invitation().expiresAt(),
                        issued.invitation().createdAt());
        if (status == InvitationStatus.REJECTED) entity.reject();
        if (status == InvitationStatus.WITHDRAWN) entity.withdraw();
        if (status == InvitationStatus.EXPIRED) entity.expire();
        if (status == InvitationStatus.ACCEPTED) entity.accept(now);
        return entity;
    }

    private String sha256(String value) {
        try {
            return HexFormat.of()
                    .formatHex(
                            java.security.MessageDigest.getInstance("SHA-256")
                                    .digest(
                                            value.getBytes(
                                                    java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new AssertionError(exception);
        }
    }
}
