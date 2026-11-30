package com.scigraphrag.core.modules.graph.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.project.enums.MemberStatus;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import com.scigraphrag.core.modules.project.enums.ProjectStatus;
import com.scigraphrag.core.modules.project.service.ProjectService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class GraphBuildActivationServiceTest {
    private final EntityManager em = mock(EntityManager.class);
    private final Query query = mock(Query.class);
    private final GraphBuildInputService access = mock(GraphBuildInputService.class);
    private final GraphBuildQueryService builds = mock(GraphBuildQueryService.class);
    private final AuditService audit = mock(AuditService.class);
    private final GraphBuildActivationService service =
            new GraphBuildActivationService(em, access, builds, audit);
    private final UUID actorId = UUID.randomUUID();
    private final UUID projectId = UUID.randomUUID();
    private final UUID buildId = UUID.randomUUID();

    @Test
    void ownerCanMakeCompletedHistoricalBuildActive() {
        var project = project();
        var result = build(true);
        when(access.authorize(actorId, projectId)).thenReturn(project);
        when(em.createNativeQuery(anyString())).thenReturn(query);
        when(query.setParameter(anyString(), any())).thenReturn(query);
        when(query.getSingleResult()).thenReturn(projectId);
        when(query.getResultList())
                .thenReturn(
                        Collections.singletonList(
                                new Object[] {"ACTIVE", false, OffsetDateTime.now()}));
        when(query.executeUpdate()).thenReturn(1);
        when(builds.get(actorId, projectId, buildId)).thenReturn(result);

        assertThat(service.activate(actorId, projectId, buildId)).isEqualTo(result);

        verify(audit)
                .record(
                        actorId,
                        project.currentMembership().id(),
                        projectId,
                        "GRAPH_BUILD_MANUALLY_ACTIVATED",
                        "GRAPH_BUILD",
                        buildId,
                        null);
    }

    @Test
    void unfinishedBuildCannotBecomeActive() {
        when(access.authorize(actorId, projectId)).thenReturn(project());
        when(em.createNativeQuery(anyString())).thenReturn(query);
        when(query.setParameter(anyString(), any())).thenReturn(query);
        when(query.getSingleResult()).thenReturn(projectId);
        when(query.getResultList())
                .thenReturn(Collections.singletonList(new Object[] {"RUNNING", false, null}));

        assertThatThrownBy(() -> service.activate(actorId, projectId, buildId))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("completed successful");
        verify(query, never()).executeUpdate();
        verify(audit, never()).record(any(), any(), any(), anyString(), anyString(), any(), any());
    }

    private ProjectService.ProjectView project() {
        var membership =
                new ProjectService.MembershipView(
                        UUID.randomUUID(),
                        projectId,
                        actorId,
                        ProjectRole.OWNER,
                        MemberStatus.ACTIVE,
                        List.of("PROJECT_VIEW", "GRAPH_VIEW", "GRAPH_BUILD_INITIATE"),
                        null,
                        null);
        return new ProjectService.ProjectView(
                projectId,
                "Project",
                null,
                ProjectStatus.ACTIVE,
                actorId,
                membership,
                null,
                null,
                null,
                null);
    }

    private GraphBuildQueryService.Build build(boolean active) {
        return new GraphBuildQueryService.Build(
                buildId,
                projectId,
                List.of(UUID.randomUUID()),
                UUID.randomUUID(),
                2,
                "graph-v1",
                "pipeline-v1",
                "ACTIVE",
                Map.of("ready", true),
                active,
                Instant.now(),
                Instant.now(),
                Instant.now());
    }
}
