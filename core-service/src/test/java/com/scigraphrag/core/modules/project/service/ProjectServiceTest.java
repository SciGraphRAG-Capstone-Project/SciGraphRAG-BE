package com.scigraphrag.core.modules.project.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.authorization.service.ProjectPermissionService;
import com.scigraphrag.core.modules.project.entity.ProjectEntity;
import com.scigraphrag.core.modules.project.entity.ProjectMemberEntity;
import com.scigraphrag.core.modules.project.entity.ResearchDomainEntity;
import com.scigraphrag.core.modules.project.enums.DomainStatus;
import com.scigraphrag.core.modules.project.enums.MemberStatus;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import com.scigraphrag.core.modules.project.enums.ProjectStatus;
import com.scigraphrag.core.modules.project.repository.ProjectJpaRepository;
import com.scigraphrag.core.modules.project.repository.ProjectMemberJpaRepository;
import com.scigraphrag.core.modules.project.repository.ResearchDomainJpaRepository;
import com.scigraphrag.core.modules.project.service.impl.ProjectServiceImpl;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;

class ProjectServiceTest {
    private final Instant now = Instant.parse("2026-11-08T00:00:00Z");
    private final UUID userId = UUID.randomUUID();
    private final UUID domainId = UUID.randomUUID();
    private ProjectJpaRepository projects;
    private ProjectMemberJpaRepository members;
    private ResearchDomainJpaRepository domains;
    private ProjectPermissionService permissions;
    private AuditService audit;
    private ProjectService service;

    @BeforeEach
    void setUp() {
        projects = mock(ProjectJpaRepository.class);
        members = mock(ProjectMemberJpaRepository.class);
        domains = mock(ResearchDomainJpaRepository.class);
        permissions = mock(ProjectPermissionService.class);
        audit = mock(AuditService.class);
        service =
                new ProjectServiceImpl(
                        projects,
                        members,
                        domains,
                        permissions,
                        audit,
                        Clock.fixed(now, ZoneOffset.UTC));
        when(projects.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(members.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(permissions.resolve(any(), any())).thenReturn(List.of("PROJECT_VIEW"));
    }

    @Test
    void createsDraftWithoutRequiringDomainOrTopicProfile() {
        ProjectService.ProjectView result =
                service.createProject(
                        userId,
                        "project-key-001",
                        new ProjectService.ProjectDraft("Alpha", "Description", null));

        assertThat(result.status()).isEqualTo(ProjectStatus.DRAFT);
        assertThat(result.researchDomainId()).isNull();
        assertThat(result.currentMembership().role()).isEqualTo(ProjectRole.OWNER);
        verify(projects).save(any(ProjectEntity.class));
        verify(members).save(any(ProjectMemberEntity.class));
    }

    @Test
    void validatesOptionalDomainWhenProvided() {
        ResearchDomainEntity domain = mock(ResearchDomainEntity.class);
        when(domain.getStatus()).thenReturn(DomainStatus.ACTIVE);
        when(domains.findById(domainId)).thenReturn(Optional.of(domain));

        ProjectService.ProjectView result =
                service.createProject(
                        userId,
                        "project-key-002",
                        new ProjectService.ProjectDraft("Alpha", null, domainId));

        assertThat(result.researchDomainId()).isEqualTo(domainId);
    }

    @Test
    void rejectsInactiveDomain() {
        ResearchDomainEntity domain = mock(ResearchDomainEntity.class);
        when(domain.getStatus()).thenReturn(DomainStatus.INACTIVE);
        when(domains.findById(domainId)).thenReturn(Optional.of(domain));

        assertThatThrownBy(
                        () ->
                                service.createProject(
                                        userId,
                                        "project-key-003",
                                        new ProjectService.ProjectDraft("Alpha", null, domainId)))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("inactive");
    }

    @Test
    void updatesDomainOnlyWhileDraft() {
        UUID projectId = UUID.randomUUID();
        ProjectEntity project = ProjectEntity.create(projectId, "Alpha", null, userId, now);
        ProjectMemberEntity owner = owner(projectId);
        ResearchDomainEntity domain = mock(ResearchDomainEntity.class);
        when(domain.getStatus()).thenReturn(DomainStatus.ACTIVE);
        when(domains.findById(domainId)).thenReturn(Optional.of(domain));
        when(projects.findById(projectId)).thenReturn(Optional.of(project));
        when(members.findByProjectIdAndUserIdAndStatus(projectId, userId, MemberStatus.ACTIVE))
                .thenReturn(Optional.of(owner));
        when(permissions.allows(owner.getId(), ProjectRole.OWNER, "PROJECT_METADATA_EDIT"))
                .thenReturn(true);

        ProjectService.ProjectView result =
                service.updateProject(userId, projectId, null, null, domainId, true);

        assertThat(result.researchDomainId()).isEqualTo(domainId);
    }

    @Test
    void archivesWithCanonicalLifecyclePermission() {
        UUID projectId = UUID.randomUUID();
        ProjectEntity project = ProjectEntity.create(projectId, "Alpha", null, userId, now);
        ProjectMemberEntity owner = owner(projectId);
        when(projects.findById(projectId)).thenReturn(Optional.of(project));
        when(members.findByProjectIdAndUserIdAndStatus(projectId, userId, MemberStatus.ACTIVE))
                .thenReturn(Optional.of(owner));
        when(permissions.allows(owner.getId(), ProjectRole.OWNER, "PROJECT_LIFECYCLE_MANAGE"))
                .thenReturn(true);

        service.archiveProject(userId, projectId);

        assertThat(project.getStatus()).isEqualTo(ProjectStatus.ARCHIVED);
    }

    @Test
    void returnsIdempotentCreateAndRejectsChangedPayload() {
        ProjectService.ProjectDraft original =
                new ProjectService.ProjectDraft("Alpha", "Description", null);
        ProjectService.ProjectView first =
                service.createProject(userId, "project-key-004", original);
        ProjectEntity stored =
                ProjectEntity.create(first.id(), "Alpha", "Description", userId, now);
        ProjectMemberEntity owner = owner(first.id());
        when(projects.findById(first.id())).thenReturn(Optional.of(stored));
        when(members.findByProjectIdAndUserIdAndStatus(first.id(), userId, MemberStatus.ACTIVE))
                .thenReturn(Optional.of(owner));

        assertThat(service.createProject(userId, "project-key-004", original).id())
                .isEqualTo(first.id());
        assertThatThrownBy(
                        () ->
                                service.createProject(
                                        userId,
                                        "project-key-004",
                                        new ProjectService.ProjectDraft("Changed", null, null)))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("Idempotency key");
    }

    @Test
    void rejectsEmptyUpdateAndMissingPermission() {
        UUID projectId = UUID.randomUUID();
        ProjectEntity project = ProjectEntity.create(projectId, "Alpha", null, userId, now);
        ProjectMemberEntity owner = owner(projectId);
        when(projects.findById(projectId)).thenReturn(Optional.of(project));
        when(members.findByProjectIdAndUserIdAndStatus(projectId, userId, MemberStatus.ACTIVE))
                .thenReturn(Optional.of(owner));

        assertThatThrownBy(() -> service.updateProject(userId, projectId, null, null, null, false))
                .hasMessageContaining("At least one field");
        assertThatThrownBy(
                        () ->
                                service.updateProject(
                                        userId, projectId, "Changed", null, null, false))
                .hasMessageContaining("permission");
    }

    @Test
    void locksDomainOutsideDraftAndRejectsArchivedMutation() {
        UUID projectId = UUID.randomUUID();
        ProjectEntity project = ProjectEntity.create(projectId, "Alpha", null, userId, now);
        ProjectMemberEntity owner = owner(projectId);
        project.archive(now);
        when(projects.findById(projectId)).thenReturn(Optional.of(project));
        when(members.findByProjectIdAndUserIdAndStatus(projectId, userId, MemberStatus.ACTIVE))
                .thenReturn(Optional.of(owner));
        when(permissions.allows(owner.getId(), ProjectRole.OWNER, "PROJECT_METADATA_EDIT"))
                .thenReturn(true);

        assertThatThrownBy(
                        () -> service.updateProject(userId, projectId, null, null, domainId, true))
                .hasMessageContaining("cannot be modified");
    }

    @Test
    void locksDomainAfterActivation() {
        UUID projectId = UUID.randomUUID();
        ProjectEntity project = mock(ProjectEntity.class);
        ProjectMemberEntity owner = owner(projectId);
        when(project.getStatus()).thenReturn(ProjectStatus.ACTIVE);
        when(projects.findById(projectId)).thenReturn(Optional.of(project));
        when(members.findByProjectIdAndUserIdAndStatus(projectId, userId, MemberStatus.ACTIVE))
                .thenReturn(Optional.of(owner));
        when(permissions.allows(owner.getId(), ProjectRole.OWNER, "PROJECT_METADATA_EDIT"))
                .thenReturn(true);

        assertThatThrownBy(
                        () -> service.updateProject(userId, projectId, null, null, domainId, true))
                .hasMessageContaining("locked");
    }

    @Test
    void returnsEmptyProjectPageWhenUserHasNoMembership() {
        when(members.findAllByUserIdAndStatus(userId, MemberStatus.ACTIVE)).thenReturn(List.of());

        ProjectService.ProjectPage result = service.listProjects(userId, 0, 20, null);

        assertThat(result.items()).isEmpty();
        assertThat(result.page().first()).isTrue();
    }

    @Test
    void listsProjectsWithStatusFilter() {
        UUID projectId = UUID.randomUUID();
        ProjectEntity project = ProjectEntity.create(projectId, "Alpha", null, userId, now);
        ProjectMemberEntity owner = owner(projectId);
        when(members.findAllByUserIdAndStatus(userId, MemberStatus.ACTIVE))
                .thenReturn(List.of(owner));
        when(members.findByProjectIdAndUserIdAndStatus(projectId, userId, MemberStatus.ACTIVE))
                .thenReturn(Optional.of(owner));
        when(projects.findAllByIdInAndStatus(any(), any(), any()))
                .thenReturn(new PageImpl<>(List.of(project)));

        assertThat(service.listProjects(userId, 0, 20, ProjectStatus.DRAFT).items()).hasSize(1);
    }

    private ProjectMemberEntity owner(UUID projectId) {
        return ProjectMemberEntity.create(
                UUID.randomUUID(), projectId, userId, ProjectRole.OWNER, now);
    }
}
