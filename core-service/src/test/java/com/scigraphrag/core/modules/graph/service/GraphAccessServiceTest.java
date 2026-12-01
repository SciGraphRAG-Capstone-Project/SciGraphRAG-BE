package com.scigraphrag.core.modules.graph.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.authorization.enums.ProjectPermissionCode;
import com.scigraphrag.core.modules.graph.service.impl.GraphBuildQueryJpaRepository;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import com.scigraphrag.core.modules.project.enums.MemberStatus;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import com.scigraphrag.core.modules.project.enums.ProjectStatus;
import com.scigraphrag.core.modules.project.service.ProjectService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class GraphAccessServiceTest {
    @Mock private IdentityDirectoryService identities;
    @Mock private ProjectService projects;
    @Mock private GraphBuildQueryJpaRepository builds;
    private GraphAccessService service;

    private final UUID actorId = UUID.randomUUID();
    private final UUID projectId = UUID.randomUUID();
    private final UUID memberId = UUID.randomUUID();
    private final UUID buildId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new GraphAccessService(identities, projects, builds);
    }

    @Test
    void allowsReadOnArchivedProjectOnlyWithMembershipPermissionAndActiveBuild() {
        member(ProjectStatus.ARCHIVED, List.of("PROJECT_VIEW", "GRAPH_VIEW"));
        when(builds.activeBuildId(projectId)).thenReturn(buildId);
        when(builds.scope(projectId, buildId))
                .thenReturn(
                        new GraphBuildQueryJpaRepository.BuildScope(buildId, 1, "ACTIVE", true));

        var access = service.require(actorId, projectId, ProjectPermissionCode.GRAPH_VIEW, false);

        assertThat(access)
                .isEqualTo(
                        new GraphAccessService.Access(
                                actorId, projectId, memberId, buildId, ProjectRole.RESEARCHER));
    }

    @Test
    void deniesMutationOnArchivedProjectEvenWhenPermissionExists() {
        member(ProjectStatus.ARCHIVED, List.of("PROJECT_VIEW", "GRAPH_CURATE"));

        assertThatThrownBy(
                        () ->
                                service.require(
                                        actorId,
                                        projectId,
                                        ProjectPermissionCode.GRAPH_CURATE,
                                        true))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode())
                                        .isEqualTo(ErrorCode.PERMISSION_DENIED));
    }

    @Test
    void resolvesHistoricalSuccessfulBuildAsReadOnly() {
        UUID activeBuildId = UUID.randomUUID();
        member(ProjectStatus.ACTIVE, List.of("PROJECT_VIEW", "GRAPH_VIEW"));
        when(builds.activeBuildId(projectId)).thenReturn(activeBuildId);
        when(builds.scope(projectId, buildId))
                .thenReturn(
                        new GraphBuildQueryJpaRepository.BuildScope(buildId, 2, "ACTIVE", false));

        var result =
                service.requireReadBuild(
                        actorId, projectId, ProjectPermissionCode.GRAPH_VIEW, buildId);

        assertThat(result.active()).isFalse();
        assertThat(result.buildNumber()).isEqualTo(2);
        assertThat(result.access().buildId()).isEqualTo(buildId);
    }

    @Test
    void deniesInactiveAccountBeforeProjectLookup() {
        when(identities.isActive(actorId)).thenReturn(false);

        assertThatThrownBy(
                        () ->
                                service.require(
                                        actorId,
                                        projectId,
                                        ProjectPermissionCode.GRAPH_VIEW,
                                        false))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode())
                                        .isEqualTo(ErrorCode.PERMISSION_DENIED));
    }

    @Test
    void deniesMemberWithoutExactPermission() {
        member(ProjectStatus.ACTIVE, List.of("PROJECT_VIEW"));

        assertThatThrownBy(
                        () ->
                                service.require(
                                        actorId, projectId, ProjectPermissionCode.GRAPH_QA, false))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode())
                                        .isEqualTo(ErrorCode.PERMISSION_DENIED));
    }

    @Test
    void reportsMissingActiveBuildOnlyAfterAuthorizationPasses() {
        member(ProjectStatus.ACTIVE, List.of("PROJECT_VIEW", "GRAPH_VIEW"));
        when(builds.activeBuildId(projectId)).thenReturn(null);

        assertThatThrownBy(
                        () ->
                                service.require(
                                        actorId,
                                        projectId,
                                        ProjectPermissionCode.GRAPH_VIEW,
                                        false))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode())
                                        .isEqualTo(ErrorCode.ACTIVE_BUILD_NOT_FOUND));
    }

    private void member(ProjectStatus status, List<String> permissions) {
        when(identities.isActive(actorId)).thenReturn(true);
        var membership =
                new ProjectService.MembershipView(
                        memberId,
                        projectId,
                        actorId,
                        ProjectRole.RESEARCHER,
                        MemberStatus.ACTIVE,
                        permissions,
                        null,
                        null);
        when(projects.getProject(actorId, projectId))
                .thenReturn(
                        new ProjectService.ProjectView(
                                projectId,
                                "Project",
                                null,
                                status,
                                UUID.randomUUID(),
                                membership,
                                null,
                                null,
                                null,
                                null));
    }
}
