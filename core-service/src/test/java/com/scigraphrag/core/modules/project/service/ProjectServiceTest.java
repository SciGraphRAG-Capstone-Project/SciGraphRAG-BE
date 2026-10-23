package com.scigraphrag.core.modules.project.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.authorization.service.ProjectPermissionService;
import com.scigraphrag.core.modules.project.entity.*;
import com.scigraphrag.core.modules.project.enums.*;
import com.scigraphrag.core.modules.project.repository.*;
import com.scigraphrag.core.modules.project.service.impl.ProjectServiceImpl;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;

class ProjectServiceTest {
    private final Instant now = Instant.parse("2026-10-21T00:00:00Z");
    private final UUID userId = UUID.randomUUID();
    private final UUID domainId = UUID.randomUUID();
    private ProjectJpaRepository projects;
    private ProjectMemberJpaRepository members;
    private ProjectTopicProfileJpaRepository profiles;
    private ResearchDomainJpaRepository domains;
    private ProjectPermissionService permissions;
    private AuditService audit;
    private ProjectService service;
    private ResearchDomainEntity domain;

    @BeforeEach
    void setUp() {
        projects = mock(ProjectJpaRepository.class);
        members = mock(ProjectMemberJpaRepository.class);
        profiles = mock(ProjectTopicProfileJpaRepository.class);
        domains = mock(ResearchDomainJpaRepository.class);
        permissions = mock(ProjectPermissionService.class);
        audit = mock(AuditService.class);
        service =
                new ProjectServiceImpl(
                        projects,
                        members,
                        profiles,
                        domains,
                        permissions,
                        audit,
                        new ObjectMapper().findAndRegisterModules(),
                        Clock.fixed(now, ZoneOffset.UTC));
        domain = mockDomain(domainId, null, DomainStatus.ACTIVE, "MED", "Medicine", 0);
        when(domains.findById(domainId)).thenReturn(Optional.of(domain));
        when(projects.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(members.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(profiles.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(permissions.resolve(any(), any())).thenReturn(List.of("PROJECT_EDIT"));
    }

    @Test
    void createsProjectOwnerProfileAndAuditAtomically() {
        AtomicReference<ProjectTopicProfileEntity> savedProfile = new AtomicReference<>();
        when(projects.findById(any())).thenReturn(Optional.empty());
        when(profiles.save(any()))
                .thenAnswer(
                        invocation -> {
                            ProjectTopicProfileEntity value = invocation.getArgument(0);
                            savedProfile.set(value);
                            return value;
                        });
        when(profiles.findByIdAndProjectId(any(), any()))
                .thenAnswer(invocation -> Optional.ofNullable(savedProfile.get()));

        ProjectService.ProjectView result =
                service.createProject(userId, "project-key-001", projectDraft());

        assertThat(result.name()).isEqualTo("Project Alpha");
        assertThat(result.currentMembership().role()).isEqualTo(ProjectRole.OWNER);
        assertThat(result.activeTopicProfile().versionNumber()).isEqualTo(1);
        assertThat(result.activeTopicProfile().domainPath())
                .extracting(ProjectService.DomainPathItem::code)
                .containsExactly("MED");
        verify(audit)
                .record(
                        eq(userId),
                        any(),
                        eq(result.id()),
                        eq("PROJECT_CREATED"),
                        eq("PROJECT"),
                        eq(result.id()),
                        isNull());
    }

    @Test
    void deniesCrossProjectReadBeforeLoadingProject() {
        UUID projectId = UUID.randomUUID();
        when(members.findByProjectIdAndUserIdAndStatus(projectId, userId, MemberStatus.ACTIVE))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getProject(userId, projectId))
                .isInstanceOf(ApiException.class)
                .hasMessage("Active Project membership is required");
        verify(projects, never()).findById(projectId);
    }

    @Test
    void deniesMutationWithoutEffectivePermission() {
        UUID projectId = UUID.randomUUID();
        ProjectMemberEntity member = member(projectId, ProjectRole.RESEARCHER);
        when(members.findByProjectIdAndUserIdAndStatus(projectId, userId, MemberStatus.ACTIVE))
                .thenReturn(Optional.of(member));
        when(permissions.allows(member.getId(), ProjectRole.RESEARCHER, "PROJECT_EDIT"))
                .thenReturn(false);

        assertThatThrownBy(() -> service.updateProject(userId, projectId, "Changed", null))
                .isInstanceOf(ApiException.class)
                .hasMessage("Required Project permission is missing");
        verify(projects, never()).findById(projectId);
    }

    @Test
    void rejectsInactiveDomainAndDuplicateKeyword() {
        when(domain.getStatus()).thenReturn(DomainStatus.INACTIVE);
        when(projects.findById(any())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.createProject(userId, "project-key-002", projectDraft()))
                .isInstanceOf(ApiException.class)
                .hasMessage("Research domain is inactive");

        ProjectService.ProjectDraft duplicate =
                new ProjectService.ProjectDraft(
                        "Project Alpha",
                        null,
                        domainId,
                        "Topic Alpha",
                        "A sufficiently detailed scope",
                        List.of("include"),
                        List.of("exclude"),
                        List.of("same", "same"));
        assertThatThrownBy(() -> service.createProject(userId, "project-key-003", duplicate))
                .isInstanceOf(ApiException.class)
                .hasMessage("Keywords must be unique");
    }

    @Test
    void buildsBoundedDomainTreeAndFiltersDescendants() {
        UUID childId = UUID.randomUUID();
        ResearchDomainEntity child =
                mockDomain(childId, domainId, DomainStatus.ACTIVE, "DERM", "Dermatology", 1);
        when(domains.findAllByStatusOrderByDisplayOrderAscNameAsc(DomainStatus.ACTIVE))
                .thenReturn(List.of(domain, child));

        List<ProjectService.ResearchDomainView> result = service.listDomains(null, "derm");

        assertThat(result).hasSize(1);
        assertThat(result.getFirst().children())
                .extracting(ProjectService.ResearchDomainView::code)
                .containsExactly("DERM");
        assertThat(service.listDomains(UUID.randomUUID(), null)).isEmpty();
    }

    @Test
    void archivesOnlyActiveAuthorizedProjectAndAudits() {
        UUID projectId = UUID.randomUUID();
        ProjectEntity project = ProjectEntity.create(projectId, "Project", null, userId, now);
        ProjectMemberEntity owner = member(projectId, ProjectRole.OWNER);
        when(members.findByProjectIdAndUserIdAndStatus(projectId, userId, MemberStatus.ACTIVE))
                .thenReturn(Optional.of(owner));
        when(permissions.allows(owner.getId(), ProjectRole.OWNER, "PROJECT_ARCHIVE"))
                .thenReturn(true);
        when(projects.findById(projectId)).thenReturn(Optional.of(project));

        service.archiveProject(userId, projectId);

        assertThat(project.getStatus()).isEqualTo(ProjectStatus.ARCHIVED);
        verify(audit)
                .record(
                        userId,
                        owner.getId(),
                        projectId,
                        "PROJECT_ARCHIVED",
                        "PROJECT",
                        projectId,
                        null);
        assertThatThrownBy(() -> service.archiveProject(userId, projectId))
                .hasMessage("Archived Project cannot be modified");
    }

    @Test
    void listsOnlyMembershipProjectsWithBoundedPaginationAndOptionalStatus() {
        assertThat(service.listProjects(userId, 0, 500, null).items()).isEmpty();

        UUID projectId = UUID.randomUUID();
        ProjectEntity project = ProjectEntity.create(projectId, "Project", null, userId, now);
        ProjectMemberEntity owner = member(projectId, ProjectRole.OWNER);
        ProjectTopicProfileEntity profile = profile(projectId, owner.getId(), UUID.randomUUID());
        project.activateProfile(profile.getId(), now);
        when(members.findAllByUserIdAndStatus(userId, MemberStatus.ACTIVE))
                .thenReturn(List.of(owner));
        when(members.findByProjectIdAndUserIdAndStatus(projectId, userId, MemberStatus.ACTIVE))
                .thenReturn(Optional.of(owner));
        when(projects.findAllByIdIn(eq(List.of(projectId)), any()))
                .thenReturn(new PageImpl<>(List.of(project)));
        when(projects.findAllByIdInAndStatus(
                        eq(List.of(projectId)), eq(ProjectStatus.ACTIVE), any()))
                .thenReturn(new PageImpl<>(List.of(project)));
        when(profiles.findByIdAndProjectId(profile.getId(), projectId))
                .thenReturn(Optional.of(profile));

        assertThat(service.listProjects(userId, 0, 20, null).items()).hasSize(1);
        assertThat(service.listProjects(userId, 0, 20, ProjectStatus.ACTIVE).items()).hasSize(1);
    }

    @Test
    void activatesImmutableNextTopicProfileAndSupersedesPrevious() {
        UUID projectId = UUID.randomUUID();
        ProjectEntity project = ProjectEntity.create(projectId, "Project", null, userId, now);
        ProjectMemberEntity owner = member(projectId, ProjectRole.OWNER);
        ProjectTopicProfileEntity previous = profile(projectId, owner.getId(), UUID.randomUUID());
        project.activateProfile(previous.getId(), now);
        when(members.findByProjectIdAndUserIdAndStatus(projectId, userId, MemberStatus.ACTIVE))
                .thenReturn(Optional.of(owner));
        when(permissions.allows(owner.getId(), ProjectRole.OWNER, "PROJECT_TOPIC_PROFILE_MANAGE"))
                .thenReturn(true);
        when(projects.findForUpdate(projectId)).thenReturn(Optional.of(project));
        when(profiles.findByIdAndProjectId(previous.getId(), projectId))
                .thenReturn(Optional.of(previous));
        when(profiles.findFirstByProjectIdOrderByVersionNumberDesc(projectId))
                .thenReturn(Optional.of(previous));
        when(profiles.findByIdAndProjectId(
                        argThat(id -> !id.equals(previous.getId())), eq(projectId)))
                .thenReturn(Optional.empty());

        ProjectService.TopicProfileView result =
                service.createTopicProfile(
                        userId,
                        projectId,
                        "profile-key-001",
                        new ProjectService.TopicProfileDraft(
                                domainId,
                                "New Topic",
                                "A sufficiently detailed new scope",
                                List.of("new include"),
                                List.of("new exclude"),
                                List.of("new-keyword")));

        assertThat(result.versionNumber()).isEqualTo(2);
        assertThat(result.active()).isTrue();
        assertThat(previous.getStatus()).isEqualTo(TopicProfileStatus.SUPERSEDED);
        assertThat(project.getActiveTopicProfileId()).isEqualTo(result.id());
        verify(audit)
                .record(
                        userId,
                        owner.getId(),
                        projectId,
                        "TOPIC_PROFILE_ACTIVATED",
                        "TOPIC_PROFILE",
                        result.id(),
                        null);
    }

    @Test
    void validatesPatchAndUpdatesOnlyProvidedMetadata() {
        UUID projectId = UUID.randomUUID();
        ProjectEntity project = ProjectEntity.create(projectId, "Project", "Old", userId, now);
        ProjectMemberEntity owner = member(projectId, ProjectRole.OWNER);
        ProjectTopicProfileEntity profile = profile(projectId, owner.getId(), UUID.randomUUID());
        project.activateProfile(profile.getId(), now);
        when(members.findByProjectIdAndUserIdAndStatus(projectId, userId, MemberStatus.ACTIVE))
                .thenReturn(Optional.of(owner));
        when(permissions.allows(owner.getId(), ProjectRole.OWNER, "PROJECT_EDIT")).thenReturn(true);
        when(projects.findById(projectId)).thenReturn(Optional.of(project));
        when(profiles.findByIdAndProjectId(profile.getId(), projectId))
                .thenReturn(Optional.of(profile));

        assertThatThrownBy(() -> service.updateProject(userId, projectId, null, null))
                .hasMessage("At least one field is required");
        assertThat(service.updateProject(userId, projectId, "Changed", null).name())
                .isEqualTo("Changed");
        assertThat(
                        service.updateProject(userId, projectId, null, " New description ")
                                .description())
                .isEqualTo("New description");
    }

    private ProjectService.ProjectDraft projectDraft() {
        return new ProjectService.ProjectDraft(
                "Project Alpha",
                "Description",
                domainId,
                "Topic Alpha",
                "A sufficiently detailed scope",
                List.of("include"),
                List.of("exclude"),
                List.of("keyword"));
    }

    private ProjectMemberEntity member(UUID projectId, ProjectRole role) {
        return ProjectMemberEntity.create(UUID.randomUUID(), projectId, userId, role, now);
    }

    private ProjectTopicProfileEntity profile(UUID projectId, UUID memberId, UUID profileId) {
        ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
        return ProjectTopicProfileEntity.create(
                profileId,
                projectId,
                1,
                domainId,
                objectMapper.valueToTree(
                        List.of(new ProjectService.DomainPathItem(domainId, "MED", "Medicine", 0))),
                "Topic",
                "Scope",
                "[\"include\"]",
                "[\"exclude\"]",
                objectMapper.valueToTree(List.of("keyword")),
                "hash",
                memberId,
                now);
    }

    private ResearchDomainEntity mockDomain(
            UUID id,
            UUID parentId,
            DomainStatus status,
            String code,
            String name,
            int displayOrder) {
        ResearchDomainEntity value = mock(ResearchDomainEntity.class);
        when(value.getId()).thenReturn(id);
        when(value.getParentId()).thenReturn(parentId);
        when(value.getStatus()).thenReturn(status);
        when(value.getCode()).thenReturn(code);
        when(value.getName()).thenReturn(name);
        when(value.getDisplayOrder()).thenReturn(displayOrder);
        return value;
    }
}
