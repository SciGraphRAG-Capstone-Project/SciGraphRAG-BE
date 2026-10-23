package com.scigraphrag.core.modules.project.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.authorization.service.ProjectPermissionService;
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
    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {};

    private final ProjectJpaRepository projects;
    private final ProjectMemberJpaRepository members;
    private final ProjectTopicProfileJpaRepository profiles;
    private final ResearchDomainJpaRepository domains;
    private final ProjectPermissionService permissions;
    private final AuditService audit;
    private final ObjectMapper objectMapper;
    private final Clock clock;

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
        List<UUID> projectIds =
                members.findAllByUserIdAndStatus(userId, MemberStatus.ACTIVE).stream()
                        .map(ProjectMemberEntity::getProjectId)
                        .toList();
        if (projectIds.isEmpty()) {
            return new ProjectPage(List.of(), new PageView(page, boundedSize, 0, 0, true, true));
        }
        Page<ProjectEntity> result =
                status == null
                        ? projects.findAllByIdIn(projectIds, PageRequest.of(page, boundedSize))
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
        requireUniqueKeywords(draft.keywords());
        UUID projectId = deterministicId("project", userId, idempotencyKey);
        Optional<ProjectEntity> existing = projects.findById(projectId);
        if (existing.isPresent()) {
            ProjectMemberEntity member = requireMember(projectId, userId);
            ProjectView original = view(existing.get(), member);
            if (!sameProjectDraft(original, draft)) {
                throw conflict(
                        ErrorCode.IDEMPOTENCY_CONFLICT,
                        "Idempotency key was reused with a different request");
            }
            return original;
        }

        ResearchDomainEntity domain = requireActiveDomain(draft.researchDomainId());
        Instant now = clock.instant();
        ProjectEntity project =
                projects.save(
                        ProjectEntity.create(
                                projectId,
                                draft.name().trim(),
                                clean(draft.description()),
                                userId,
                                now));
        ProjectMemberEntity owner =
                members.save(
                        ProjectMemberEntity.create(
                                UUID.randomUUID(), projectId, userId, ProjectRole.OWNER, now));
        TopicProfileDraft profileDraft =
                new TopicProfileDraft(
                        draft.researchDomainId(),
                        draft.topicName(),
                        draft.scopeDescription(),
                        draft.inclusionCriteria(),
                        draft.exclusionCriteria(),
                        draft.keywords());
        ProjectTopicProfileEntity profile =
                profiles.save(
                        newProfile(
                                projectId,
                                1,
                                domain,
                                owner.getId(),
                                profileDraft,
                                now,
                                UUID.randomUUID()));
        project.activateProfile(profile.getId(), now);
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
    public ProjectView updateProject(UUID userId, UUID projectId, String name, String description) {
        if (name == null && description == null) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    ErrorCode.VALIDATION_ERROR,
                    "At least one field is required");
        }
        ProjectMemberEntity member = requirePermission(projectId, userId, "PROJECT_EDIT");
        ProjectEntity project = requireActiveProject(projectId);
        project.updateMetadata(
                name == null ? null : name.trim(), clean(description), clock.instant());
        audit.record(
                userId, member.getId(), projectId, "PROJECT_UPDATED", "PROJECT", projectId, null);
        return view(project, member);
    }

    @Override
    @Transactional
    public void archiveProject(UUID userId, UUID projectId) {
        ProjectMemberEntity member = requirePermission(projectId, userId, "PROJECT_ARCHIVE");
        ProjectEntity project = requireActiveProject(projectId);
        project.archive(clock.instant());
        audit.record(
                userId, member.getId(), projectId, "PROJECT_ARCHIVED", "PROJECT", projectId, null);
    }

    @Override
    @Transactional(readOnly = true)
    public List<TopicProfileView> listTopicProfiles(UUID userId, UUID projectId) {
        requireMember(projectId, userId);
        ProjectEntity project = requireProject(projectId);
        return profiles.findAllByProjectIdOrderByVersionNumberDesc(projectId).stream()
                .map(
                        profile ->
                                profileView(
                                        profile,
                                        Objects.equals(
                                                project.getActiveTopicProfileId(),
                                                profile.getId())))
                .toList();
    }

    @Override
    @Transactional
    public TopicProfileView createTopicProfile(
            UUID userId, UUID projectId, String idempotencyKey, TopicProfileDraft draft) {
        requireUniqueKeywords(draft.keywords());
        ProjectMemberEntity member =
                requirePermission(projectId, userId, "PROJECT_TOPIC_PROFILE_MANAGE");
        ProjectEntity project =
                projects.findForUpdate(projectId)
                        .orElseThrow(() -> notFound("Project was not found"));
        if (project.getStatus() != ProjectStatus.ACTIVE) {
            throw conflict(
                    ErrorCode.INVALID_STATE_TRANSITION,
                    "Archived Project cannot change topic profile");
        }
        UUID profileId = deterministicId("topic-profile:" + projectId, userId, idempotencyKey);
        Optional<ProjectTopicProfileEntity> existing =
                profiles.findByIdAndProjectId(profileId, projectId);
        if (existing.isPresent()) {
            TopicProfileView original =
                    profileView(
                            existing.get(),
                            Objects.equals(project.getActiveTopicProfileId(), profileId));
            if (!sameTopicDraft(original, draft)) {
                throw conflict(
                        ErrorCode.IDEMPOTENCY_CONFLICT,
                        "Idempotency key was reused with a different request");
            }
            return original;
        }
        ResearchDomainEntity domain = requireActiveDomain(draft.researchDomainId());
        Instant now = clock.instant();
        ProjectTopicProfileEntity previous =
                profiles.findByIdAndProjectId(project.getActiveTopicProfileId(), projectId)
                        .orElseThrow(
                                () ->
                                        conflict(
                                                ErrorCode.TOPIC_PROFILE_REQUIRED,
                                                "Active topic profile is missing"));
        previous.supersede(now);
        int nextVersion =
                profiles.findFirstByProjectIdOrderByVersionNumberDesc(projectId)
                                .map(ProjectTopicProfileEntity::getVersionNumber)
                                .orElse(0)
                        + 1;
        ProjectTopicProfileEntity profile =
                profiles.save(
                        newProfile(
                                projectId,
                                nextVersion,
                                domain,
                                member.getId(),
                                draft,
                                now,
                                profileId));
        project.activateProfile(profileId, now);
        audit.record(
                userId,
                member.getId(),
                projectId,
                "TOPIC_PROFILE_ACTIVATED",
                "TOPIC_PROFILE",
                profileId,
                null);
        return profileView(profile, true);
    }

    private ProjectView view(ProjectEntity project, ProjectMemberEntity member) {
        ProjectTopicProfileEntity profile =
                profiles.findByIdAndProjectId(project.getActiveTopicProfileId(), project.getId())
                        .orElseThrow(
                                () ->
                                        conflict(
                                                ErrorCode.TOPIC_PROFILE_REQUIRED,
                                                "Active topic profile is missing"));
        return new ProjectView(
                project.getId(),
                project.getName(),
                project.getDescription(),
                project.getStatus(),
                profileView(profile, true),
                new MembershipView(
                        member.getId(),
                        member.getProjectId(),
                        member.getUserId(),
                        member.getRole(),
                        member.getStatus(),
                        permissions.resolve(member.getId(), member.getRole()),
                        member.getJoinedAt(),
                        member.getRemovedAt()),
                project.getCreatedAt(),
                project.getUpdatedAt());
    }

    private TopicProfileView profileView(ProjectTopicProfileEntity profile, boolean active) {
        return new TopicProfileView(
                profile.getId(),
                profile.getProjectId(),
                profile.getVersionNumber(),
                profile.getResearchDomainId(),
                objectMapper.convertValue(
                        profile.getDomainPathSnapshot(),
                        new TypeReference<List<DomainPathItem>>() {}),
                profile.getTopicName(),
                profile.getScopeDescription(),
                readList(profile.getInclusionCriteria()),
                readList(profile.getExclusionCriteria()),
                objectMapper.convertValue(profile.getKeywords(), STRING_LIST),
                active,
                profile.getContentHash(),
                profile.getAuthoredByMemberId(),
                profile.getCreatedAt(),
                profile.getSupersededAt());
    }

    private ProjectTopicProfileEntity newProfile(
            UUID projectId,
            int version,
            ResearchDomainEntity domain,
            UUID memberId,
            TopicProfileDraft draft,
            Instant now,
            UUID profileId) {
        List<DomainPathItem> path = domainPath(domain);
        String inclusion = writeJson(draft.inclusionCriteria());
        String exclusion = writeJson(draft.exclusionCriteria());
        JsonNode keywords = objectMapper.valueToTree(draft.keywords());
        JsonNode pathJson = objectMapper.valueToTree(path);
        String hash =
                sha256Hex(
                        writeJson(
                                List.of(
                                        domain.getId(),
                                        path,
                                        draft.topicName().trim(),
                                        draft.scopeDescription().trim(),
                                        draft.inclusionCriteria(),
                                        draft.exclusionCriteria(),
                                        draft.keywords())));
        return ProjectTopicProfileEntity.create(
                profileId,
                projectId,
                version,
                domain.getId(),
                pathJson,
                draft.topicName().trim(),
                draft.scopeDescription().trim(),
                inclusion,
                exclusion,
                keywords,
                hash,
                memberId,
                now);
    }

    private List<DomainPathItem> domainPath(ResearchDomainEntity selected) {
        List<ResearchDomainEntity> reversed = new ArrayList<>();
        Set<UUID> visited = new HashSet<>();
        ResearchDomainEntity current = selected;
        while (current != null) {
            if (!visited.add(current.getId())) {
                throw conflict(
                        ErrorCode.INVALID_STATE_TRANSITION,
                        "Research domain hierarchy contains a cycle");
            }
            reversed.add(current);
            current =
                    current.getParentId() == null
                            ? null
                            : domains.findById(current.getParentId())
                                    .orElseThrow(
                                            () ->
                                                    notFound(
                                                            "Research domain ancestor was not found"));
        }
        Collections.reverse(reversed);
        List<DomainPathItem> path = new ArrayList<>();
        for (int index = 0; index < reversed.size(); index++) {
            ResearchDomainEntity item = reversed.get(index);
            path.add(new DomainPathItem(item.getId(), item.getCode(), item.getName(), index));
        }
        return List.copyOf(path);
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

    private ProjectMemberEntity requirePermission(UUID projectId, UUID userId, String code) {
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

    private ProjectEntity requireActiveProject(UUID projectId) {
        ProjectEntity project = requireProject(projectId);
        if (project.getStatus() != ProjectStatus.ACTIVE) {
            throw conflict(
                    ErrorCode.INVALID_STATE_TRANSITION, "Archived Project cannot be modified");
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
        return Objects.equals(original.name(), draft.name().trim())
                && Objects.equals(original.description(), clean(draft.description()))
                && sameTopicDraft(
                        original.activeTopicProfile(),
                        new TopicProfileDraft(
                                draft.researchDomainId(),
                                draft.topicName(),
                                draft.scopeDescription(),
                                draft.inclusionCriteria(),
                                draft.exclusionCriteria(),
                                draft.keywords()));
    }

    private boolean sameTopicDraft(TopicProfileView original, TopicProfileDraft draft) {
        return Objects.equals(original.researchDomainId(), draft.researchDomainId())
                && Objects.equals(original.topicName(), draft.topicName().trim())
                && Objects.equals(original.scopeDescription(), draft.scopeDescription().trim())
                && Objects.equals(original.inclusionCriteria(), draft.inclusionCriteria())
                && Objects.equals(original.exclusionCriteria(), draft.exclusionCriteria())
                && Objects.equals(original.keywords(), draft.keywords());
    }

    private void requireUniqueKeywords(List<String> keywords) {
        if (new HashSet<>(keywords).size() != keywords.size()) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    ErrorCode.VALIDATION_ERROR,
                    "Keywords must be unique");
        }
    }

    private UUID deterministicId(String namespace, UUID userId, String key) {
        byte[] hash =
                sha256((namespace + ":" + userId + ":" + key).getBytes(StandardCharsets.UTF_8));
        ByteBuffer bytes = ByteBuffer.wrap(hash);
        long most = bytes.getLong();
        long least = bytes.getLong();
        most = (most & 0xffffffffffff0fffL) | 0x0000000000005000L;
        least = (least & 0x3fffffffffffffffL) | 0x8000000000000000L;
        return new UUID(most, least);
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException(
                    "Could not serialize approved Project value", exception);
        }
    }

    private List<String> readList(String value) {
        try {
            return objectMapper.readValue(value, STRING_LIST);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Stored Project value is invalid", exception);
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

    private String clean(String value) {
        return value == null ? null : value.trim();
    }

    private ApiException notFound(String message) {
        return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.RESOURCE_NOT_FOUND, message);
    }

    private ApiException conflict(ErrorCode code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message);
    }
}
