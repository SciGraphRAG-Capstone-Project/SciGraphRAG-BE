package com.scigraphrag.core.modules.project.service.impl;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.authorization.enums.ProjectPermissionCode;
import com.scigraphrag.core.modules.authorization.service.ProjectPermissionService;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import com.scigraphrag.core.modules.project.entity.*;
import com.scigraphrag.core.modules.project.enums.*;
import com.scigraphrag.core.modules.project.repository.*;
import com.scigraphrag.core.modules.project.service.ProjectService;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ProjectServiceImpl implements ProjectService {
    private static final int MAX_PAGE_SIZE = 100;

    private final ProjectJpaRepository projects;
    private final ProjectMemberJpaRepository members;
    private final ResearchDomainJpaRepository domains;
    private final ProjectPermissionService permissions;
    private final AuditService audit;
    private final Clock clock;
    private final IdentityDirectoryService identities;

    @Override
    @Transactional(readOnly = true)
    public List<ResearchDomainView> listDomains(UUID parentId, String query) {
        List<ResearchDomainEntity> active =
                domains.findAllByStatusOrderByDisplayOrderAscNameAsc(DomainStatus.ACTIVE);
        Map<UUID, List<ResearchDomainEntity>> byParent =
                active.stream()
                        .collect(
                                Collectors.groupingBy(
                                        value ->
                                                value.getParentId() == null
                                                        ? new UUID(0, 0)
                                                        : value.getParentId(),
                                        LinkedHashMap::new,
                                        Collectors.toList()));
        String normalizedQuery = query == null ? null : query.trim().toLowerCase(Locale.ROOT);
        UUID root = parentId == null ? new UUID(0, 0) : parentId;
        return byParent.getOrDefault(root, List.of()).stream()
                .map(value -> domainTree(value, byParent, 0, new HashSet<>()))
                .filter(value -> matchesDomainTree(value, normalizedQuery))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public ProjectPage listProjects(UUID userId, int page, int size, ProjectStatus status) {
        int boundedSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        if (status == ProjectStatus.PURGED) {
            return new ProjectPage(List.of(), new PageView(page, boundedSize, 0, 0, true, true));
        }
        List<UUID> projectIds =
                members.findAllByUserIdAndStatus(userId, MemberStatus.ACTIVE).stream()
                        .map(ProjectMemberEntity::getProjectId)
                        .toList();
        if (projectIds.isEmpty()) {
            return new ProjectPage(List.of(), new PageView(page, boundedSize, 0, 0, true, true));
        }
        Page<ProjectEntity> result =
                status == null
                        ? projects.findAllByIdInAndStatusIn(
                                projectIds,
                                List.of(
                                        ProjectStatus.DRAFT,
                                        ProjectStatus.ACTIVE,
                                        ProjectStatus.ARCHIVED),
                                PageRequest.of(page, boundedSize))
                        : projects.findAllByIdInAndStatus(
                                projectIds, status, PageRequest.of(page, boundedSize));
        return new ProjectPage(
                result.getContent().stream()
                        .map(project -> view(project, requireMember(project.getId(), userId)))
                        .toList(),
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
    public ProjectView createProject(UUID userId, String idempotencyKey, ProjectDraft draft) {
        if (!identities.isActive(userId)) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    ErrorCode.PERMISSION_DENIED,
                    "An active account is required");
        }
        UUID projectId = deterministicId("project", userId, idempotencyKey);
        Optional<ProjectEntity> existing = projects.findById(projectId);
        if (existing.isPresent()) {
            ProjectView original = view(existing.get(), requireMember(projectId, userId));
            if (!sameProjectDraft(original, draft)) {
                throw conflict(
                        ErrorCode.IDEMPOTENCY_CONFLICT,
                        "Idempotency key was reused with a different request");
            }
            return original;
        }
        if (draft.researchDomainId() != null) requireActiveDomain(draft.researchDomainId());
        Instant now = clock.instant();
        ProjectEntity project =
                ProjectEntity.create(
                        projectId, draft.name().trim(), clean(draft.description()), userId, now);
        project.updateSettings(null, null, draft.researchDomainId(), true, now);
        projects.save(project);
        ProjectMemberEntity owner =
                members.save(
                        ProjectMemberEntity.create(
                                UUID.randomUUID(), projectId, userId, ProjectRole.OWNER, now));
        audit.record(
                userId, owner.getId(), projectId, "PROJECT_CREATED", "PROJECT", projectId, null);
        return view(project, owner);
    }

    @Override
    @Transactional(readOnly = true)
    public ProjectView getProject(UUID userId, UUID projectId) {
        ProjectMemberEntity member = requireMember(projectId, userId);
        return view(requireProject(projectId), member);
    }

    @Override
    @Transactional
    public UUID requirePaperIngestAccessForUpdate(UUID userId, UUID projectId) {
        if (!identities.isActive(userId)) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN, ErrorCode.PERMISSION_DENIED, "Active account required");
        }
        ProjectEntity project = requireProjectForUpdate(projectId);
        if (project.getStatus() != ProjectStatus.ACTIVE) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.INVALID_STATE_TRANSITION,
                    "Project must be ACTIVE");
        }
        return requirePermission(projectId, userId, ProjectPermissionCode.PAPER_INGEST).getId();
    }

    @Override
    @Transactional
    public ProjectView updateProject(
            UUID userId,
            UUID projectId,
            String name,
            String description,
            UUID researchDomainId,
            boolean updateDomain) {
        if (name == null && description == null && !updateDomain) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    ErrorCode.VALIDATION_ERROR,
                    "At least one field is required");
        }
        ProjectMemberEntity member =
                requirePermission(projectId, userId, ProjectPermissionCode.PROJECT_METADATA_EDIT);
        ProjectEntity project = requireEditableProject(projectId);
        if (updateDomain) {
            if (project.getStatus() != ProjectStatus.DRAFT) {
                throw conflict(
                        ErrorCode.INVALID_STATE_TRANSITION,
                        "Research domain is locked after Project activation");
            }
            requireActiveDomain(researchDomainId);
        }
        project.updateSettings(
                name == null ? null : name.trim(),
                clean(description),
                researchDomainId,
                updateDomain,
                clock.instant());
        audit.record(
                userId, member.getId(), projectId, "PROJECT_UPDATED", "PROJECT", projectId, null);
        return view(project, member);
    }

    @Override
    @Transactional
    public ProjectView archiveProject(UUID userId, UUID projectId) {
        ProjectMemberEntity member =
                requirePermission(
                        projectId, userId, ProjectPermissionCode.PROJECT_LIFECYCLE_MANAGE);
        ProjectEntity project = requireProjectForUpdate(projectId);
        if (project.getStatus() != ProjectStatus.ACTIVE) {
            throw invalidLifecycle("Only an active Project can be archived");
        }
        project.archive(clock.instant());
        audit.record(
                userId, member.getId(), projectId, "PROJECT_ARCHIVED", "PROJECT", projectId, null);
        return view(project, member);
    }

    @Override
    @Transactional
    public ProjectView activateProject(UUID userId, UUID projectId) {
        ProjectMemberEntity member =
                requirePermission(
                        projectId, userId, ProjectPermissionCode.PROJECT_LIFECYCLE_MANAGE);
        ProjectEntity project = requireProjectForUpdate(projectId);
        if (project.getStatus() != ProjectStatus.DRAFT) {
            throw invalidLifecycle("Only a draft Project can be activated");
        }
        if (project.getResearchDomainId() == null) {
            throw invalidLifecycle("Project activation requires a research domain");
        }
        requireActiveDomain(project.getResearchDomainId());
        project.activate(clock.instant());
        audit.record(
                userId, member.getId(), projectId, "PROJECT_ACTIVATED", "PROJECT", projectId, null);
        return view(project, member);
    }

    @Override
    @Transactional
    public ProjectView unarchiveProject(UUID userId, UUID projectId) {
        ProjectMemberEntity member =
                requirePermission(
                        projectId, userId, ProjectPermissionCode.PROJECT_LIFECYCLE_MANAGE);
        ProjectEntity project = requireProjectForUpdate(projectId);
        if (project.getStatus() != ProjectStatus.ARCHIVED) {
            throw invalidLifecycle("Only an archived Project can be unarchived");
        }
        project.unarchive(clock.instant());
        audit.record(
                userId,
                member.getId(),
                projectId,
                "PROJECT_UNARCHIVED",
                "PROJECT",
                projectId,
                null);
        return view(project, member);
    }

    @Override
    @Transactional
    public void moveToRecycleBin(UUID userId, UUID projectId) {
        ProjectMemberEntity member =
                requirePermission(
                        projectId, userId, ProjectPermissionCode.PROJECT_LIFECYCLE_MANAGE);
        ProjectEntity project = requireProjectForUpdate(projectId);
        try {
            project.moveToRecycleBin(clock.instant());
        } catch (IllegalStateException exception) {
            throw invalidLifecycle(exception.getMessage());
        }
        audit.record(
                userId,
                member.getId(),
                projectId,
                "PROJECT_MOVED_TO_RECYCLE_BIN",
                "PROJECT",
                projectId,
                null);
    }

    @Override
    @Transactional
    public ProjectView restoreProject(UUID userId, UUID projectId) {
        ProjectMemberEntity member =
                requirePermission(
                        projectId, userId, ProjectPermissionCode.PROJECT_LIFECYCLE_MANAGE);
        ProjectEntity project = requireProjectForUpdate(projectId);
        Instant now = clock.instant();
        if (project.getStatus() != ProjectStatus.RECYCLE_BIN) {
            throw invalidLifecycle("Only a recycled Project can be restored");
        }
        if (project.getPurgeAfter() == null || !now.isBefore(project.getPurgeAfter())) {
            throw invalidLifecycle("Project restore window has expired");
        }
        if (project.getPreDeleteStatus() == ProjectStatus.ACTIVE) {
            if (project.getResearchDomainId() == null) {
                throw invalidLifecycle("Active Project restore requires a research domain");
            }
            requireActiveDomain(project.getResearchDomainId());
        }
        try {
            project.restore(now);
        } catch (IllegalStateException exception) {
            throw invalidLifecycle(exception.getMessage());
        }
        audit.record(
                userId, member.getId(), projectId, "PROJECT_RESTORED", "PROJECT", projectId, null);
        return view(project, member);
    }

    @Override
    @Transactional
    public void permanentlyDeleteProject(UUID userId, UUID projectId) {
        ProjectMemberEntity member =
                requirePermission(
                        projectId, userId, ProjectPermissionCode.PROJECT_LIFECYCLE_MANAGE);
        ProjectEntity project = requireProjectForUpdate(projectId);
        try {
            project.markPurged(clock.instant());
        } catch (IllegalStateException exception) {
            throw invalidLifecycle(exception.getMessage());
        }
        audit.record(
                userId,
                member.getId(),
                projectId,
                "PROJECT_PERMANENT_DELETE_ACCEPTED",
                "PROJECT",
                projectId,
                null);
    }

    private ProjectView view(ProjectEntity project, ProjectMemberEntity member) {
        return new ProjectView(
                project.getId(),
                project.getName(),
                project.getDescription(),
                project.getStatus(),
                project.getResearchDomainId(),
                new MembershipView(
                        member.getId(),
                        member.getProjectId(),
                        member.getUserId(),
                        member.getRole(),
                        member.getStatus(),
                        permissions.resolve(member.getId(), member.getRole()),
                        member.getJoinedAt(),
                        member.getRemovedAt()),
                project.getDeletedAt(),
                project.getPurgeAfter(),
                project.getCreatedAt(),
                project.getUpdatedAt());
    }

    private ResearchDomainView domainTree(
            ResearchDomainEntity domain,
            Map<UUID, List<ResearchDomainEntity>> byParent,
            int level,
            Set<UUID> ancestors) {
        if (!ancestors.add(domain.getId())) {
            throw conflict(
                    ErrorCode.INVALID_STATE_TRANSITION,
                    "Research domain hierarchy contains a cycle");
        }
        List<ResearchDomainView> children =
                byParent.getOrDefault(domain.getId(), List.of()).stream()
                        .map(
                                child ->
                                        domainTree(
                                                child,
                                                byParent,
                                                level + 1,
                                                new HashSet<>(ancestors)))
                        .toList();
        return new ResearchDomainView(
                domain.getId(),
                domain.getParentId(),
                domain.getCode(),
                domain.getName(),
                domain.getDescription(),
                domain.getStatus(),
                domain.getDisplayOrder(),
                level,
                children);
    }

    private boolean matchesDomainTree(ResearchDomainView value, String query) {
        if (query == null || query.isBlank()) return true;
        return value.code().toLowerCase(Locale.ROOT).contains(query)
                || value.name().toLowerCase(Locale.ROOT).contains(query)
                || value.children().stream().anyMatch(child -> matchesDomainTree(child, query));
    }

    private ProjectMemberEntity requireMember(UUID projectId, UUID userId) {
        return members.findByProjectIdAndUserIdAndStatus(projectId, userId, MemberStatus.ACTIVE)
                .orElseThrow(
                        () ->
                                new ApiException(
                                        HttpStatus.FORBIDDEN,
                                        ErrorCode.MEMBERSHIP_REQUIRED,
                                        "Active Project membership is required"));
    }

    private ProjectMemberEntity requirePermission(
            UUID projectId, UUID userId, ProjectPermissionCode code) {
        ProjectMemberEntity member = requireMember(projectId, userId);
        if (!permissions.allows(member.getId(), member.getRole(), code)) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN,
                    ErrorCode.PERMISSION_DENIED,
                    "Required Project permission is missing");
        }
        return member;
    }

    private ProjectEntity requireProject(UUID projectId) {
        return projects.findById(projectId).orElseThrow(() -> notFound("Project was not found"));
    }

    private ProjectEntity requireProjectForUpdate(UUID projectId) {
        return projects.findForUpdate(projectId)
                .orElseThrow(() -> notFound("Project was not found"));
    }

    private ProjectEntity requireEditableProject(UUID projectId) {
        ProjectEntity project = requireProject(projectId);
        if (project.getStatus() != ProjectStatus.DRAFT
                && project.getStatus() != ProjectStatus.ACTIVE) {
            throw conflict(
                    ErrorCode.INVALID_STATE_TRANSITION,
                    "Archived or deleted Project cannot be modified");
        }
        return project;
    }

    private ResearchDomainEntity requireActiveDomain(UUID domainId) {
        ResearchDomainEntity domain =
                domains.findById(domainId)
                        .orElseThrow(() -> notFound("Research domain was not found"));
        if (domain.getStatus() != DomainStatus.ACTIVE) {
            throw conflict(ErrorCode.DOMAIN_INACTIVE, "Research domain is inactive");
        }
        return domain;
    }

    private boolean sameProjectDraft(ProjectView original, ProjectDraft draft) {
        return original.name().equals(draft.name().trim())
                && Objects.equals(original.description(), clean(draft.description()))
                && Objects.equals(original.researchDomainId(), draft.researchDomainId());
    }

    private UUID deterministicId(String namespace, UUID userId, String key) {
        byte[] hash =
                sha256((namespace + ":" + userId + ":" + key).getBytes(StandardCharsets.UTF_8));
        ByteBuffer bytes = ByteBuffer.wrap(hash);
        long most = (bytes.getLong() & 0xffffffffffff0fffL) | 0x0000000000005000L;
        long least = (bytes.getLong() & 0x3fffffffffffffffL) | 0x8000000000000000L;
        return new UUID(most, least);
    }

    private byte[] sha256(byte[] value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private String clean(String value) {
        return value == null ? null : value.trim();
    }

    private ApiException notFound(String message) {
        return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.RESOURCE_NOT_FOUND, message);
    }

    private ApiException conflict(ErrorCode code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message);
    }

    private ApiException invalidLifecycle(String message) {
        return conflict(ErrorCode.INVALID_STATE_TRANSITION, message);
    }
}
