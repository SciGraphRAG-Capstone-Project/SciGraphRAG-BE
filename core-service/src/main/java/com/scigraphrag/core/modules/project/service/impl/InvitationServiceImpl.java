package com.scigraphrag.core.modules.project.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.config.project.ProjectInvitationProperties;
import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.authorization.enums.ProjectPermissionCode;
import com.scigraphrag.core.modules.authorization.service.ProjectPermissionService;
import com.scigraphrag.core.modules.identity.enums.UserStatus;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import com.scigraphrag.core.modules.messaging.outbox.TransactionalEventStore;
import com.scigraphrag.core.modules.project.entity.ProjectInvitationEntity;
import com.scigraphrag.core.modules.project.entity.ProjectMemberEntity;
import com.scigraphrag.core.modules.project.enums.*;
import com.scigraphrag.core.modules.project.repository.*;
import com.scigraphrag.core.modules.project.service.InvitationDeliveryPort;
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
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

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
    private final InvitationDeliveryPort delivery;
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
    @Transactional(readOnly = true)
    public InvitationPreview preview(UUID actorUserId, String rawToken) {
        validateRawToken(rawToken);
        ProjectInvitationEntity invitation =
                invitations
                        .findByTokenHash(sha256Hex(rawToken))
                        .orElseThrow(() -> invalidInvitation("Invitation is not available"));
        IdentityDirectoryService.UserAccount invitee =
                identities
                        .findById(actorUserId)
                        .filter(value -> value.status() == UserStatus.ACTIVE)
                        .filter(value -> identities.isActive(value.id()))
                        .orElseThrow(() -> invalidInvitation("Invitation is not available"));
        if (!MessageDigest.isEqual(
                        invitee.normalizedEmail().getBytes(StandardCharsets.UTF_8),
                        invitation.getInviteeEmailSnapshot().getBytes(StandardCharsets.UTF_8))
                || (invitation.getInviteeUserId() != null
                        && !invitation.getInviteeUserId().equals(actorUserId))) {
            throw invitationEmailMismatch();
        }
        var project =
                projects.findById(invitation.getProjectId())
                        .orElseThrow(() -> invalidInvitation("Invitation is not available"));
        InvitationStatus effectiveStatus = invitation.getStatus();
        if (effectiveStatus == InvitationStatus.PENDING
                && !invitation.getExpiresAt().isAfter(clock.instant())) {
            effectiveStatus = InvitationStatus.EXPIRED;
        }
        return new InvitationPreview(
                project.getId(),
                project.getName(),
                invitation.getRole(),
                effectiveStatus,
                invitation.getExpiresAt());
    }

    @Override
    @Transactional
    public IssuedInvitation create(
            UUID actorUserId, UUID projectId, String idempotencyKey, InvitationDraft draft) {
        ProjectMemberEntity owner = requireOwner(actorUserId, projectId);
        requireActiveProjectForUpdate(projectId);
        String email = normalizeEmail(draft.email());
        requireInvitableRole(draft.role());

        Optional<IdentityDirectoryService.UserAccount> invitee =
                identities.findByNormalizedEmail(email);
        if (invitee.isPresent()
                && invitee.get().status() == UserStatus.ACTIVE
                && members.findByProjectIdAndUserIdAndStatus(
                                projectId, invitee.get().id(), MemberStatus.ACTIVE)
                        .isPresent()) {
            throw duplicate("User is already an active Project member");
        }

        UUID invitationId = deterministicId(actorUserId, projectId, idempotencyKey);
        String rawToken = rawToken(invitationId);
        Optional<ProjectInvitationEntity> existing = invitations.findById(invitationId);
        if (existing.isPresent()) {
            InvitationView original = view(existing.get());
            if (!sameDraft(original, email, draft.role(), List.of())) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        ErrorCode.IDEMPOTENCY_CONFLICT,
                        "Idempotency key was reused with a different invitation request");
            }
            if (existing.get().getStatus() == InvitationStatus.PENDING) {
                deliverAfterCommit(email, rawToken, existing.get().getExpiresAt());
            }
            return new IssuedInvitation(original, rawToken);
        }

        Instant now = clock.instant();
        invitations.expirePending(projectId, email, now);
        Optional<ProjectInvitationEntity> pending =
                invitations.findPendingByProjectIdAndEmailForUpdate(projectId, email);
        if (pending.isPresent()) {
            ProjectInvitationEntity existingPending = pending.get();
            if (existingPending.getRole() != draft.role()) {
                throw duplicate(
                        "A pending invitation with a different role already exists for this email and Project");
            }
            String existingToken = rawToken(existingPending.getId());
            deliverAfterCommit(email, existingToken, existingPending.getExpiresAt());
            return new IssuedInvitation(view(existingPending), existingToken);
        }
        ProjectInvitationEntity invitation =
                invitations.save(
                        ProjectInvitationEntity.create(
                                invitationId,
                                projectId,
                                invitee.map(IdentityDirectoryService.UserAccount::id).orElse(null),
                                owner.getId(),
                                email,
                                draft.role(),
                                objectMapper.valueToTree(List.of()),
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
        deliverAfterCommit(email, rawToken, invitation.getExpiresAt());
        return new IssuedInvitation(view(invitation), rawToken);
    }

    @Override
    @Transactional
    public InvitationView revoke(UUID actorUserId, UUID projectId, UUID invitationId) {
        ProjectMemberEntity owner = requireOwner(actorUserId, projectId);
        ProjectInvitationEntity invitation =
                invitations
                        .findByIdAndProjectIdForUpdate(invitationId, projectId)
                        .orElseThrow(() -> notFound("Invitation was not found"));
        expireIfNeeded(invitation, clock.instant());
        if (invitation.getStatus() != InvitationStatus.PENDING) {
            throw invalidState("Only a pending invitation can be revoked");
        }
        invitation.revoke();
        audit.record(
                actorUserId,
                owner.getId(),
                projectId,
                "PROJECT_INVITATION_REVOKED",
                "PROJECT_INVITATION",
                invitationId,
                null);
        appendEvent(invitation, "project.invitation.revoked");
        return view(invitation);
    }

    @Override
    @Transactional
    public ProjectService.MembershipView accept(UUID actorUserId, String rawToken) {
        Instant now = clock.instant();
        ProjectInvitationEntity invitation = requireByToken(rawToken);
        expireIfNeeded(invitation, now);
        if (invitation.getStatus() == InvitationStatus.EXPIRED) {
            throw invitationExpired();
        }
        requireActiveProjectForUpdate(invitation.getProjectId());
        IdentityDirectoryService.UserAccount invitee =
                identities
                        .findById(actorUserId)
                        .filter(value -> value.status() == UserStatus.ACTIVE)
                        .filter(value -> identities.isActive(value.id()))
                        .orElseThrow(() -> invalidInvitation("Invitation is not claimable"));
        if (invitation.getStatus() == InvitationStatus.ACCEPTED
                && actorUserId.equals(invitation.getInviteeUserId())) {
            ProjectMemberEntity existingMember =
                    members.findByInvitationId(invitation.getId())
                            .orElseThrow(
                                    () ->
                                            invalidInvitation(
                                                    "Accepted invitation has no membership outcome"));
            return membershipView(existingMember);
        }
        if (invitation.getStatus() != InvitationStatus.PENDING) {
            throw invalidInvitation("Invitation is not claimable");
        }
        if (!MessageDigest.isEqual(
                invitee.normalizedEmail().getBytes(StandardCharsets.UTF_8),
                invitation.getInviteeEmailSnapshot().getBytes(StandardCharsets.UTF_8))) {
            throw invitationEmailMismatch();
        }
        if (invitation.getInviteeUserId() != null
                && !invitation.getInviteeUserId().equals(actorUserId)) {
            throw invitationEmailMismatch();
        }
        invitation.bindInvitee(actorUserId);

        if (members.findByProjectIdAndUserIdAndStatus(
                        invitation.getProjectId(), actorUserId, MemberStatus.ACTIVE)
                .isPresent()) {
            throw invalidInvitation("Invitation is not claimable");
        }
        ProjectMemberEntity member =
                members.save(
                        ProjectMemberEntity.create(
                                UUID.randomUUID(),
                                invitation.getProjectId(),
                                actorUserId,
                                invitation.getRole(),
                                invitation.getId(),
                                now));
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
        return membershipView(member);
    }

    @Override
    @Transactional
    public void decline(UUID actorUserId, String rawToken) {
        ProjectInvitationEntity invitation = requireByToken(rawToken);
        expireIfNeeded(invitation, clock.instant());
        if (invitation.getStatus() == InvitationStatus.EXPIRED) throw invitationExpired();
        if (invitation.getStatus() != InvitationStatus.PENDING) {
            throw invalidInvitation("Invitation is not claimable");
        }
        IdentityDirectoryService.UserAccount invitee =
                identities
                        .findById(actorUserId)
                        .filter(value -> value.status() == UserStatus.ACTIVE)
                        .filter(value -> identities.isActive(value.id()))
                        .orElseThrow(() -> invalidInvitation("Invitation is not claimable"));
        if (!invitee.normalizedEmail().equals(invitation.getInviteeEmailSnapshot())) {
            throw invitationEmailMismatch();
        }
        invitation.bindInvitee(actorUserId);
        invitation.decline();
        audit.record(
                actorUserId,
                null,
                invitation.getProjectId(),
                "PROJECT_INVITATION_DECLINED",
                "PROJECT_INVITATION",
                invitation.getId(),
                null);
        appendEvent(invitation, "project.invitation.declined");
    }

    private ProjectInvitationEntity requireByToken(String rawToken) {
        validateRawToken(rawToken);
        ProjectInvitationEntity invitation =
                invitations
                        .findByTokenHashForUpdate(sha256Hex(rawToken))
                        .orElseThrow(() -> invalidInvitation("Invitation is not claimable"));
        return invitation;
    }

    private void validateRawToken(String rawToken) {
        if (rawToken == null || rawToken.length() < 32 || rawToken.length() > 512) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    ErrorCode.VALIDATION_ERROR,
                    "Invitation token is malformed");
        }
    }

    private ProjectMemberEntity requireOwner(UUID actorUserId, UUID projectId) {
        if (!identities.isActive(actorUserId)) {
            throw forbidden("Active account is required");
        }
        ProjectMemberEntity member =
                members.findByProjectIdAndUserIdAndStatus(
                                projectId, actorUserId, MemberStatus.ACTIVE)
                        .orElseThrow(() -> forbidden("Active Project membership is required"));
        if (member.getRole() != ProjectRole.OWNER
                || !permissions.allows(
                        member.getId(), member.getRole(), ProjectPermissionCode.MEMBER_MANAGE)) {
            throw forbidden("Project Owner permission is required");
        }
        return member;
    }

    private void requireActiveProjectForUpdate(UUID projectId) {
        if (projects.findForUpdate(projectId)
                .filter(
                        value ->
                                value.getStatus() == ProjectStatus.DRAFT
                                        || value.getStatus() == ProjectStatus.ACTIVE)
                .isEmpty()) {
            throw membershipLocked("Project does not accept membership changes");
        }
    }

    private ProjectService.MembershipView membershipView(ProjectMemberEntity member) {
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

    private void deliverAfterCommit(String email, String token, Instant expiresAt) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            delivery.deliver(email, token, expiresAt);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        delivery.deliver(email, token, expiresAt);
                    }
                });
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

    private boolean sameDraft(
            InvitationView original,
            String email,
            ProjectRole role,
            List<OverrideDraft> requested) {
        return original.email().equals(email)
                && original.role() == role
                && original.requestedPermissionOverrides().equals(requested);
    }

    private String normalizeEmail(String email) {
        String normalized = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
        if (!normalized.contains("@") || normalized.startsWith("@") || normalized.endsWith("@")) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    ErrorCode.VALIDATION_ERROR,
                    "Invitation email is invalid");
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
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("invitationId", invitation.getId());
            event.put("projectId", invitation.getProjectId());
            event.put("inviteeUserId", invitation.getInviteeUserId());
            event.put("expiresAt", invitation.getExpiresAt());
            String payload = objectMapper.writeValueAsString(event);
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

    private ApiException invalidInvitation(String message) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.INVITATION_INVALID_OR_USED, message);
    }

    private ApiException invitationExpired() {
        return new ApiException(
                HttpStatus.CONFLICT, ErrorCode.INVITATION_EXPIRED, "Invitation has expired");
    }

    private ApiException invitationEmailMismatch() {
        return new ApiException(
                HttpStatus.FORBIDDEN,
                ErrorCode.INVITATION_EMAIL_MISMATCH,
                "Invitation does not belong to the authenticated account");
    }

    private ApiException membershipLocked(String message) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.PROJECT_MEMBERSHIP_LOCKED, message);
    }

    private ApiException forbidden(String message) {
        return new ApiException(HttpStatus.FORBIDDEN, ErrorCode.PERMISSION_DENIED, message);
    }

    private ApiException notFound(String message) {
        return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.RESOURCE_NOT_FOUND, message);
    }
}
