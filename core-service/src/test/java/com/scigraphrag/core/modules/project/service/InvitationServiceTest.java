package com.scigraphrag.core.modules.project.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.config.project.ProjectInvitationProperties;
import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.authorization.enums.ProjectPermissionCode;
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
    private final InvitationDeliveryPort delivery = mock(InvitationDeliveryPort.class);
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
                        delivery,
                        new ProjectInvitationProperties(Duration.ofDays(7), PEPPER),
                        objectMapper,
                        Clock.fixed(now, ZoneOffset.UTC));
        when(members.findByProjectIdAndUserIdAndStatus(projectId, ownerUserId, MemberStatus.ACTIVE))
                .thenReturn(Optional.of(owner));
        when(permissions.allows(
                        owner.getId(), ProjectRole.OWNER, ProjectPermissionCode.MEMBER_MANAGE))
                .thenReturn(true);
        when(projects.findForUpdate(projectId))
                .thenReturn(
                        Optional.of(
                                ProjectEntity.create(
                                        projectId, "Project", null, ownerUserId, now)));
        when(projects.findById(projectId))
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
        when(identities.findById(inviteeUserId))
                .thenReturn(
                        Optional.of(
                                new IdentityDirectoryService.UserAccount(
                                        inviteeUserId,
                                        "invitee@gmail.com",
                                        "Invitee",
                                        UserStatus.ACTIVE)));
        when(identities.isActive(ownerUserId)).thenReturn(true);
        when(identities.isActive(inviteeUserId)).thenReturn(true);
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
        verify(delivery, times(2))
                .deliver("invitee@gmail.com", first.rawToken(), now.plus(Duration.ofDays(7)));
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
                                                "invitee@gmail.com", ProjectRole.CURATOR)))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("Idempotency key");

        when(invitations.findById(any())).thenReturn(Optional.empty());
        when(invitations.findPendingByProjectIdAndEmailForUpdate(projectId, "invitee@gmail.com"))
                .thenReturn(Optional.of(invitation(first, InvitationStatus.PENDING)));
        assertThat(service.create(ownerUserId, projectId, "other-key", draft()).invitation().id())
                .isEqualTo(first.invitation().id());

        assertThatThrownBy(
                        () ->
                                service.create(
                                        ownerUserId,
                                        projectId,
                                        "different-role-key",
                                        new InvitationService.InvitationDraft(
                                                "invitee@gmail.com", ProjectRole.CURATOR)))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("different role");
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
                                                "not-an-email", ProjectRole.RESEARCHER)))
                .hasMessageContaining("invalid");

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
    void acceptsExactlyOnceForIntendedActiveAccountWithFreshRoleDefaults() {
        InvitationService.IssuedInvitation issued =
                service.create(ownerUserId, projectId, "accept-key", draft());
        ProjectInvitationEntity entity = invitation(issued, InvitationStatus.PENDING);
        when(invitations.findByTokenHashForUpdate(entity.getInvitationTokenHash()))
                .thenReturn(Optional.of(entity));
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
        verify(permissions, never()).applyInitialOverrides(any(), any(), anyList(), any());
        when(members.findByInvitationId(entity.getId()))
                .thenReturn(
                        Optional.of(
                                ProjectMemberEntity.create(
                                        membership.id(),
                                        projectId,
                                        inviteeUserId,
                                        ProjectRole.RESEARCHER,
                                        entity.getId(),
                                        now)));
        assertThat(service.accept(inviteeUserId, issued.rawToken()).id())
                .isEqualTo(membership.id());
        verify(members, times(1)).save(any());
    }

    @Test
    void previewsInvitationForMatchingActiveAccountWithoutMutatingIt() {
        InvitationService.IssuedInvitation issued =
                service.create(ownerUserId, projectId, "preview-key", draft());
        ProjectInvitationEntity entity = invitation(issued, InvitationStatus.PENDING);
        when(invitations.findByTokenHash(entity.getInvitationTokenHash()))
                .thenReturn(Optional.of(entity));
        clearInvocations(invitations, projects, identities);

        InvitationService.InvitationPreview preview =
                service.preview(inviteeUserId, issued.rawToken());

        assertThat(preview.projectId()).isEqualTo(projectId);
        assertThat(preview.projectName()).isEqualTo("Project");
        assertThat(preview.role()).isEqualTo(ProjectRole.RESEARCHER);
        assertThat(preview.status()).isEqualTo(InvitationStatus.PENDING);
        assertThat(preview.expiresAt()).isEqualTo(issued.invitation().expiresAt());
        assertThat(entity.getStatus()).isEqualTo(InvitationStatus.PENDING);
        verify(invitations, never()).save(any());
    }

    @Test
    void previewDerivesExpiredStatusAndRejectsAnotherAccount() {
        String rawToken = "x".repeat(32);
        ProjectInvitationEntity expired =
                ProjectInvitationEntity.create(
                        UUID.randomUUID(),
                        projectId,
                        inviteeUserId,
                        owner.getId(),
                        "invitee@gmail.com",
                        ProjectRole.CURATOR,
                        objectMapper.createArrayNode(),
                        sha256(rawToken),
                        now.minusSeconds(1),
                        now.minus(Duration.ofDays(8)));
        when(invitations.findByTokenHash(expired.getInvitationTokenHash()))
                .thenReturn(Optional.of(expired));

        assertThat(service.preview(inviteeUserId, rawToken).status())
                .isEqualTo(InvitationStatus.EXPIRED);
        assertThat(expired.getStatus()).isEqualTo(InvitationStatus.PENDING);

        UUID wrongUserId = UUID.randomUUID();
        when(identities.findById(wrongUserId))
                .thenReturn(
                        Optional.of(
                                new IdentityDirectoryService.UserAccount(
                                        wrongUserId,
                                        "wrong@example.org",
                                        "Wrong",
                                        UserStatus.ACTIVE)));
        when(identities.isActive(wrongUserId)).thenReturn(true);
        assertThatThrownBy(() -> service.preview(wrongUserId, rawToken))
                .hasMessageContaining("does not belong");
    }

    @Test
    void rejectsWrongUserExpiredClaimAndSupportsRejectAndWithdraw() {
        InvitationService.IssuedInvitation issued =
                service.create(ownerUserId, projectId, "state-key", draft());
        ProjectInvitationEntity pending = invitation(issued, InvitationStatus.PENDING);
        when(invitations.findByTokenHashForUpdate(pending.getInvitationTokenHash()))
                .thenReturn(Optional.of(pending));
        UUID wrongUserId = UUID.randomUUID();
        when(identities.findById(wrongUserId))
                .thenReturn(
                        Optional.of(
                                new IdentityDirectoryService.UserAccount(
                                        wrongUserId,
                                        "wrong@example.org",
                                        "Wrong",
                                        UserStatus.ACTIVE)));
        when(identities.isActive(wrongUserId)).thenReturn(true);
        assertThatThrownBy(() -> service.accept(wrongUserId, issued.rawToken()))
                .hasMessageContaining("does not belong");

        service.decline(inviteeUserId, issued.rawToken());
        assertThat(pending.getStatus()).isEqualTo(InvitationStatus.DECLINED);
        verify(events).append(any(), eq(pending.getId()), eq("project.invitation.declined"), any());

        ProjectInvitationEntity withdrawable = invitation(issued, InvitationStatus.PENDING);
        when(invitations.findByIdAndProjectIdForUpdate(withdrawable.getId(), projectId))
                .thenReturn(Optional.of(withdrawable));
        assertThat(service.revoke(ownerUserId, projectId, withdrawable.getId()).status())
                .isEqualTo(InvitationStatus.REVOKED);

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
                .hasMessage("Invitation has expired");
        assertThat(expired.getStatus()).isEqualTo(InvitationStatus.EXPIRED);
    }

    @Test
    void createsInvitationForUnregisteredEmailWithoutPermissionOverrides() {
        when(identities.findByNormalizedEmail("new.user@example.org")).thenReturn(Optional.empty());

        InvitationService.IssuedInvitation issued =
                service.create(
                        ownerUserId,
                        projectId,
                        "unregistered-key",
                        new InvitationService.InvitationDraft(
                                "New.User@Example.org", ProjectRole.CURATOR));

        assertThat(issued.invitation().email()).isEqualTo("new.user@example.org");
        assertThat(issued.invitation().requestedPermissionOverrides()).isEmpty();
    }

    @Test
    void rejectsMalformedTokenAndOwnerRoleInvitation() {
        assertThatThrownBy(() -> service.accept(inviteeUserId, "short"))
                .hasMessageContaining("malformed");
        assertThatThrownBy(
                        () ->
                                service.create(
                                        ownerUserId,
                                        projectId,
                                        "owner-role-key",
                                        new InvitationService.InvitationDraft(
                                                "invitee@gmail.com", ProjectRole.OWNER)))
                .hasMessageContaining("RESEARCHER or CURATOR");
    }

    @Test
    void listsAndExpiresPendingInvitations() {
        ProjectInvitationEntity expired =
                ProjectInvitationEntity.create(
                        UUID.randomUUID(),
                        projectId,
                        inviteeUserId,
                        owner.getId(),
                        "invitee@gmail.com",
                        ProjectRole.RESEARCHER,
                        objectMapper.createArrayNode(),
                        "expired-list-hash",
                        now.minusSeconds(1),
                        now.minus(Duration.ofDays(8)));
        when(invitations.findAllByProjectId(eq(projectId), any()))
                .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(expired)));

        InvitationService.InvitationPage result = service.list(ownerUserId, projectId, 0, 20);

        assertThat(result.items().getFirst().status()).isEqualTo(InvitationStatus.EXPIRED);
    }

    private InvitationService.InvitationDraft draft() {
        return new InvitationService.InvitationDraft(" Invitee@GMAIL.com ", ProjectRole.RESEARCHER);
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
        if (status == InvitationStatus.DECLINED) entity.decline();
        if (status == InvitationStatus.REVOKED) entity.revoke();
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
