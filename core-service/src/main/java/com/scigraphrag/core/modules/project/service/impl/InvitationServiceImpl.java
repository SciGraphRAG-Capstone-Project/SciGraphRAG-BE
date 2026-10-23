package com.scigraphrag.core.modules.project.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.config.project.ProjectInvitationProperties;
import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.authorization.service.ProjectPermissionService;
import com.scigraphrag.core.modules.identity.enums.UserStatus;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import com.scigraphrag.core.modules.messaging.outbox.TransactionalEventStore;
import com.scigraphrag.core.modules.project.entity.ProjectInvitationEntity;
import com.scigraphrag.core.modules.project.entity.ProjectMemberEntity;
import com.scigraphrag.core.modules.project.enums.*;
import com.scigraphrag.core.modules.project.repository.*;
import com.scigraphrag.core.modules.project.service.InvitationService;
import com.scigraphrag.core.modules.project.service.ProjectService;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class InvitationServiceImpl implements InvitationService {
    private static final int MAX_PAGE_SIZE = 100;
    private static final TypeReference<List<OverrideDraft>> OVERRIDE_LIST =
            new TypeReference<>() {};

    private final ProjectInvitationJpaRepository invitations;
    private final ProjectMemberJpaRepository members;
    private final ProjectJpaRepository projects;
    private final IdentityDirectoryService identities;
    private final ProjectPermissionService permissions;
    private final AuditService audit;
    private final TransactionalEventStore events;
    private final ProjectInvitationProperties properties;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    @Override
    @Transactional
    public InvitationPage list(UUID actorUserId, UUID projectId, int page, int size) {
        requireOwner(actorUserId, projectId);
        int boundedSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        Page<ProjectInvitationEntity> result =
                invitations.findAllByProjectId(
                        projectId,
                        PageRequest.of(
                                page, boundedSize, Sort.by(Sort.Direction.DESC, "createdAt")));
        Instant now = clock.instant();
        result.getContent().forEach(value -> expireIfNeeded(value, now));
        return new InvitationPage(
                result.getContent().stream().map(this::view).toList(),
                new ProjectService.PageView(
                        result.getNumber(),
                        result.getSize(),
                        result.getTotalElements(),
                        result.getTotalPages(),
                        result.isFirst(),
                        result.isLast()));
    }

    @Override
    @Transactional
    public IssuedInvitation create(
            UUID actorUserId, UUID projectId, String idempotencyKey, InvitationDraft draft) {
        ProjectMemberEntity owner = requireOwner(actorUserId, projectId);
        requireActiveProjectForUpdate(projectId);
        String email = normalizeGmail(draft.email());
        requireInvitableRole(draft.role());
        List<OverrideDraft> overrides = safeOverrides(draft.permissionOverrides());
        permissions.validateOverrides(toPermissionDrafts(overrides));

        IdentityDirectoryService.UserAccount invitee =
                identities
                        .findByNormalizedEmail(email)
                        .filter(value -> value.status() == UserStatus.ACTIVE)
                        .orElseThrow(
                                () ->
                                        new ApiException(
                                                HttpStatus.NOT_FOUND,
                                                ErrorCode.RESOURCE_NOT_FOUND,
                                                "An active registered Gmail account was not found"));
        if (members.findByProjectIdAndUserIdAndStatus(projectId, invitee.id(), MemberStatus.ACTIVE)
                .isPresent()) {
            throw duplicate("User is already an active Project member");
        }

        UUID invitationId = deterministicId(actorUserId, projectId, idempotencyKey);
        String rawToken = rawToken(invitationId);
        Optional<ProjectInvitationEntity> existing = invitations.findById(invitationId);
        if (existing.isPresent()) {
            InvitationView original = view(existing.get());
            if (!sameDraft(original, email, draft.role(), overrides)) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        ErrorCode.IDEMPOTENCY_CONFLICT,
                        "Idempotency key was reused with a different invitation request");
            }
            return new IssuedInvitation(original, rawToken);
        }

        Instant now = clock.instant();
        invitations.expirePending(projectId, invitee.id(), now);
        if (invitations.existsByProjectIdAndInviteeUserIdAndStatus(
                projectId, invitee.id(), InvitationStatus.PENDING)) {
            throw duplicate("An active invitation already exists for this user and Project");
        }
        ProjectInvitationEntity invitation =
                invitations.save(
                        ProjectInvitationEntity.create(
                                invitationId,
                                projectId,
                                invitee.id(),
                                owner.getId(),
                                email,
                                draft.role(),
                                objectMapper.valueToTree(overrides),
                                sha256Hex(rawToken),
                                now.plus(properties.lifetime()),
                                now));
        audit.record(
                actorUserId,
                owner.getId(),
                projectId,
                "PROJECT_INVITATION_CREATED",
                "PROJECT_INVITATION",
                invitationId,
                null);
        appendEvent(invitation, "project.invitation.created");
        return new IssuedInvitation(view(invitation), rawToken);
    }

    @Override
    @Transactional
    public InvitationView withdraw(UUID actorUserId, UUID projectId, UUID invitationId) {
        ProjectMemberEntity owner = requireOwner(actorUserId, projectId);
        ProjectInvitationEntity invitation =
                invitations
                        .findByIdAndProjectIdForUpdate(invitationId, projectId)
                        .orElseThrow(() -> notFound("Invitation was not found"));
        expireIfNeeded(invitation, clock.instant());
        if (invitation.getStatus() != InvitationStatus.PENDING) {
            throw invalidState("Only a pending invitation can be withdrawn");
        }
        invitation.withdraw();
        audit.record(
                actorUserId,
                owner.getId(),
                projectId,
                "PROJECT_INVITATION_WITHDRAWN",
                "PROJECT_INVITATION",
                invitationId,
                null);
        appendEvent(invitation, "project.invitation.withdrawn");
        return view(invitation);
    }

    @Override
    @Transactional
    public ProjectService.MembershipView accept(UUID actorUserId, String rawToken) {
        Instant now = clock.instant();
        ProjectInvitationEntity invitation = requireClaimable(rawToken, actorUserId, now);
        requireActiveProject(invitation.getProjectId());
        IdentityDirectoryService.UserAccount invitee =
                identities
                        .findById(actorUserId)
                        .filter(value -> value.status() == UserStatus.ACTIVE)
                        .orElseThrow(() -> invalidState("Invitation is not claimable"));
        if (!MessageDigest.isEqual(
                invitee.normalizedEmail().getBytes(StandardCharsets.UTF_8),
                invitation.getInviteeEmailSnapshot().getBytes(StandardCharsets.UTF_8))) {
            throw forbidden("Invitation does not belong to the authenticated account");
        }

        Optional<ProjectMemberEntity> existing =
                members.findByProjectIdAndUserId(invitation.getProjectId(), actorUserId);
        if (existing.filter(value -> value.getStatus() == MemberStatus.ACTIVE).isPresent()) {
            throw invalidState("Invitation is not claimable");
        }
        ProjectMemberEntity member;
        if (existing.isPresent()) {
            member = existing.get();
            permissions.clearOverrides(member.getId());
            member.reactivate(invitation.getRole(), invitation.getId(), now);
        } else {
            member =
                    members.save(
                            ProjectMemberEntity.create(
                                    UUID.randomUUID(),
                                    invitation.getProjectId(),
                                    actorUserId,
                                    invitation.getRole(),
                                    invitation.getId(),
                                    now));
        }
        List<OverrideDraft> requested = readOverrides(invitation.getPermissionOverrideJson());
        permissions.applyInitialOverrides(
                member.getId(),
                invitation.getInviterMemberId(),
                toPermissionDrafts(requested),
                now);
        invitation.accept(now);
        audit.record(
                actorUserId,
                member.getId(),
                invitation.getProjectId(),
                "PROJECT_INVITATION_ACCEPTED",
                "PROJECT_INVITATION",
                invitation.getId(),
                null);
        appendEvent(invitation, "project.invitation.accepted");
        return new ProjectService.MembershipView(
                member.getId(),
                member.getProjectId(),
                member.getUserId(),
                member.getRole(),
                member.getStatus(),
                permissions.resolve(member.getId(), member.getRole()),
                member.getJoinedAt(),
                member.getRemovedAt());
    }

    @Override
    @Transactional
    public void reject(UUID actorUserId, String rawToken) {
        ProjectInvitationEntity invitation =
                requireClaimable(rawToken, actorUserId, clock.instant());
        invitation.reject();
        audit.record(
                actorUserId,
                null,
                invitation.getProjectId(),
                "PROJECT_INVITATION_REJECTED",
                "PROJECT_INVITATION",
                invitation.getId(),
                null);
        appendEvent(invitation, "project.invitation.rejected");
    }

    private ProjectInvitationEntity requireClaimable(
            String rawToken, UUID actorUserId, Instant now) {
        if (rawToken == null || rawToken.length() < 32 || rawToken.length() > 512) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    ErrorCode.VALIDATION_ERROR,
                    "Invitation token is malformed");
        }
        ProjectInvitationEntity invitation =
                invitations
                        .findByTokenHashForUpdate(sha256Hex(rawToken))
                        .orElseThrow(() -> invalidState("Invitation is not claimable"));
        expireIfNeeded(invitation, now);
        if (invitation.getInviteeUserId() == null
                || !invitation.getInviteeUserId().equals(actorUserId)) {
            throw forbidden("Invitation does not belong to the authenticated account");
        }
        if (invitation.getStatus() != InvitationStatus.PENDING) {
            throw invalidState("Invitation is not claimable");
        }
        return invitation;
    }

    private ProjectMemberEntity requireOwner(UUID actorUserId, UUID projectId) {
        ProjectMemberEntity member =
                members.findByProjectIdAndUserIdAndStatus(
                                projectId, actorUserId, MemberStatus.ACTIVE)
                        .orElseThrow(() -> forbidden("Active Project membership is required"));
        if (member.getRole() != ProjectRole.OWNER
                || !permissions.allows(member.getId(), member.getRole(), "PROJECT_MEMBER_MANAGE")) {
            throw forbidden("Project Owner permission is required");
        }
        return member;
    }

    private void requireActiveProject(UUID projectId) {
        if (projects.findByIdAndStatus(projectId, ProjectStatus.ACTIVE).isEmpty()) {
            throw notFound("Active Project was not found");
        }
    }

    private void requireActiveProjectForUpdate(UUID projectId) {
        if (projects.findForUpdate(projectId)
                .filter(value -> value.getStatus() == ProjectStatus.ACTIVE)
                .isEmpty()) {
            throw notFound("Active Project was not found");
        }
    }

    private void expireIfNeeded(ProjectInvitationEntity invitation, Instant now) {
        if (invitation.getStatus() == InvitationStatus.PENDING
                && !invitation.getExpiresAt().isAfter(now)) {
            invitation.expire();
        }
    }

    private InvitationView view(ProjectInvitationEntity invitation) {
        return new InvitationView(
                invitation.getId(),
                invitation.getProjectId(),
                invitation.getInviteeEmailSnapshot(),
                invitation.getRole(),
                invitation.getStatus(),
                readOverrides(invitation.getPermissionOverrideJson()),
                invitation.getExpiresAt(),
                invitation.getCreatedAt());
    }

    private List<OverrideDraft> readOverrides(JsonNode value) {
        if (value == null || value.isNull()) return List.of();
        return objectMapper.convertValue(value, OVERRIDE_LIST);
    }

    private List<OverrideDraft> safeOverrides(List<OverrideDraft> value) {
        return value == null ? List.of() : List.copyOf(value);
    }

    private List<ProjectPermissionService.OverrideDraft> toPermissionDrafts(
            List<OverrideDraft> values) {
        return values.stream()
                .map(
                        value ->
                                new ProjectPermissionService.OverrideDraft(
                                        value.permissionCode(), value.effect(), value.reason()))
                .toList();
    }

    private boolean sameDraft(
            InvitationView original,
            String email,
            ProjectRole role,
            List<OverrideDraft> requested) {
        return original.email().equals(email)
                && original.role() == role
                && original.requestedPermissionOverrides().equals(requested);
    }

    private String normalizeGmail(String email) {
        String normalized = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
        if (!normalized.endsWith("@gmail.com")) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    ErrorCode.VALIDATION_ERROR,
                    "Invitation email must be a registered Gmail address");
        }
        return normalized;
    }

    private void requireInvitableRole(ProjectRole role) {
        if (role != ProjectRole.RESEARCHER && role != ProjectRole.CURATOR) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    ErrorCode.VALIDATION_ERROR,
                    "Invitation role must be RESEARCHER or CURATOR");
        }
    }

    private UUID deterministicId(UUID actorUserId, UUID projectId, String key) {
        byte[] hash =
                sha256(
                        ("project-invitation:" + actorUserId + ":" + projectId + ":" + key)
                                .getBytes(StandardCharsets.UTF_8));
        ByteBuffer bytes = ByteBuffer.wrap(hash);
        long most = (bytes.getLong() & 0xffffffffffff0fffL) | 0x0000000000005000L;
        long least = (bytes.getLong() & 0x3fffffffffffffffL) | 0x8000000000000000L;
        return new UUID(most, least);
    }

    private String rawToken(UUID invitationId) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(
                    new SecretKeySpec(
                            properties.tokenPepper().getBytes(StandardCharsets.UTF_8),
                            "HmacSHA256"));
            return Base64.getUrlEncoder()
                    .withoutPadding()
                    .encodeToString(
                            mac.doFinal(invitationId.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException(
                    "Invitation token derivation is unavailable", exception);
        }
    }

    private String sha256Hex(String value) {
        return HexFormat.of().formatHex(sha256(value.getBytes(StandardCharsets.UTF_8)));
    }

    private byte[] sha256(byte[] value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private void appendEvent(ProjectInvitationEntity invitation, String eventType) {
        try {
            String payload =
                    objectMapper.writeValueAsString(
                            Map.of(
                                    "invitationId", invitation.getId(),
                                    "projectId", invitation.getProjectId(),
                                    "inviteeUserId", invitation.getInviteeUserId(),
                                    "expiresAt", invitation.getExpiresAt()));
            events.append(
                    UUID.nameUUIDFromBytes(
                            (eventType + ":" + invitation.getId())
                                    .getBytes(StandardCharsets.UTF_8)),
                    invitation.getId(),
                    eventType,
                    payload);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Could not serialize invitation event", exception);
        }
    }

    private ApiException duplicate(String message) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.DUPLICATE_RESOURCE, message);
    }

    private ApiException invalidState(String message) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.INVALID_STATE_TRANSITION, message);
    }

    private ApiException forbidden(String message) {
        return new ApiException(HttpStatus.FORBIDDEN, ErrorCode.PERMISSION_DENIED, message);
    }

    private ApiException notFound(String message) {
        return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.RESOURCE_NOT_FOUND, message);
    }
}
