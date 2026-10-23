package com.scigraphrag.core.modules.project.service;

import com.scigraphrag.core.modules.project.enums.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface ProjectService {
    List<ResearchDomainView> listDomains(UUID parentId, String query);

    ProjectPage listProjects(UUID userId, int page, int size, ProjectStatus status);

    ProjectView createProject(UUID userId, String idempotencyKey, ProjectDraft draft);

    ProjectView getProject(UUID userId, UUID projectId);

    ProjectView updateProject(UUID userId, UUID projectId, String name, String description);

    void archiveProject(UUID userId, UUID projectId);

    List<TopicProfileView> listTopicProfiles(UUID userId, UUID projectId);

    TopicProfileView createTopicProfile(
            UUID userId, UUID projectId, String idempotencyKey, TopicProfileDraft draft);

    record ProjectDraft(
            String name,
            String description,
            UUID researchDomainId,
            String topicName,
            String scopeDescription,
            List<String> inclusionCriteria,
            List<String> exclusionCriteria,
            List<String> keywords) {}

    record TopicProfileDraft(
            UUID researchDomainId,
            String topicName,
            String scopeDescription,
            List<String> inclusionCriteria,
            List<String> exclusionCriteria,
            List<String> keywords) {}

    record DomainPathItem(UUID id, String code, String name, int level) {}

    record ResearchDomainView(
            UUID id,
            UUID parentId,
            String code,
            String name,
            String description,
            DomainStatus status,
            int level,
            List<ResearchDomainView> children) {}

    record TopicProfileView(
            UUID id,
            UUID projectId,
            int versionNumber,
            UUID researchDomainId,
            List<DomainPathItem> domainPath,
            String topicName,
            String scopeDescription,
            List<String> inclusionCriteria,
            List<String> exclusionCriteria,
            List<String> keywords,
            boolean active,
            String contentHash,
            UUID createdByMemberId,
            Instant createdAt,
            Instant supersededAt) {}

    record MembershipView(
            UUID id,
            UUID projectId,
            UUID userId,
            ProjectRole role,
            MemberStatus status,
            List<String> effectivePermissions,
            Instant joinedAt,
            Instant removedAt) {}

    record ProjectView(
            UUID id,
            String name,
            String description,
            ProjectStatus status,
            TopicProfileView activeTopicProfile,
            MembershipView currentMembership,
            Instant createdAt,
            Instant updatedAt) {}

    record PageView(
            int page, int size, long totalElements, int totalPages, boolean first, boolean last) {}

    record ProjectPage(List<ProjectView> items, PageView page) {}
}
