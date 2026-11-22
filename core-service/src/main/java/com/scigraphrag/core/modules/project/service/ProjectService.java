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

    UUID requirePaperIngestAccessForUpdate(UUID userId, UUID projectId);

    ProjectView updateProject(
            UUID userId,
            UUID projectId,
            String name,
            String description,
            UUID researchDomainId,
            boolean updateDomain);

    ProjectView archiveProject(UUID userId, UUID projectId);

    ProjectView activateProject(UUID userId, UUID projectId);

    ProjectView unarchiveProject(UUID userId, UUID projectId);

    void moveToRecycleBin(UUID userId, UUID projectId);

    ProjectView restoreProject(UUID userId, UUID projectId);

    void permanentlyDeleteProject(UUID userId, UUID projectId);

    record ProjectDraft(String name, String description, UUID researchDomainId) {}

    record DomainPathItem(UUID id, String code, String name, int level) {}

    record ResearchDomainView(
            UUID id,
            UUID parentId,
            String code,
            String name,
            String description,
            DomainStatus status,
            int displayOrder,
            int level,
            List<ResearchDomainView> children) {}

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
            UUID researchDomainId,
            MembershipView currentMembership,
            Instant deletedAt,
            Instant purgeAfter,
            Instant createdAt,
            Instant updatedAt) {}

    record PageView(
            int page, int size, long totalElements, int totalPages, boolean first, boolean last) {}

    record ProjectPage(List<ProjectView> items, PageView page) {}
}
