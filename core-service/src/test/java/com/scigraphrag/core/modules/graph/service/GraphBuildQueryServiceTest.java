package com.scigraphrag.core.modules.graph.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.graph.service.impl.GraphBuildQueryJpaRepository;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import com.scigraphrag.core.modules.paper.entity.PaperEntity;
import com.scigraphrag.core.modules.project.enums.MemberStatus;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import com.scigraphrag.core.modules.project.enums.ProjectStatus;
import com.scigraphrag.core.modules.project.service.ProjectService;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class GraphBuildQueryServiceTest {
    private final GraphBuildQueryJpaRepository repository =
            mock(GraphBuildQueryJpaRepository.class);
    private final ProjectService projects = mock(ProjectService.class);
    private final IdentityDirectoryService identities = mock(IdentityDirectoryService.class);
    private final GraphBuildQueryService service =
            new GraphBuildQueryService(repository, projects, identities, new ObjectMapper());
    private final UUID actor = UUID.randomUUID();
    private final UUID project = UUID.randomUUID();
    private final UUID build = UUID.randomUUID();
    private final UUID paper = UUID.randomUUID();

    @Test
    void authorizedMemberSeesOnlyProjectBuildMetadata() {
        member(ProjectStatus.ACTIVE, List.of("PROJECT_VIEW", "GRAPH_VIEW"));
        when(repository.find(project, build)).thenReturn(row());
        var result = service.get(actor, project, build);
        assertThat(result.id()).isEqualTo(build);
        assertThat(result.paperIds()).containsExactly(paper);
        assertThat(result.papers()).hasSize(1);
        assertThat(result.papers().getFirst().paperId()).isEqualTo(paper);
        assertThat(result.status()).isEqualTo("ACTIVE");
        assertThat(result.qualitySummary()).containsEntry("ready", true);
    }

    @Test
    void buildDetailShowsSelectedPaperMetadataAndFrozenSource() {
        member(ProjectStatus.ACTIVE, List.of("PROJECT_VIEW", "GRAPH_VIEW"));
        when(repository.find(project, build)).thenReturn(row());
        PaperEntity selected = mock(PaperEntity.class);
        when(selected.getId()).thenReturn(paper);
        when(selected.getProjectId()).thenReturn(project);
        when(selected.getCanonicalTitle()).thenReturn("Aspirin trial");
        when(selected.getAuthors()).thenReturn(List.of("A. Scientist"));
        when(selected.getPublicationYear()).thenReturn(2024);
        when(selected.getNormalizedDoi()).thenReturn("10.1000/trial");
        when(repository.paper(project, paper)).thenReturn(selected);

        var detail = service.get(actor, project, build).papers().getFirst();

        assertThat(detail.title()).isEqualTo("Aspirin trial");
        assertThat(detail.authors()).containsExactly("A. Scientist");
        assertThat(detail.publicationYear()).isEqualTo(2024);
        assertThat(detail.doi()).isEqualTo("10.1000/trial");
        assertThat(detail.sourceSha256()).isEqualTo("a".repeat(64));
        assertThat(detail.processingConfigId()).isEqualTo("parse-v1");
    }

    @Test
    void buildDetailRejectsPaperMetadataOutsideProjectScope() {
        member(ProjectStatus.ACTIVE, List.of("PROJECT_VIEW", "GRAPH_VIEW"));
        when(repository.find(project, build)).thenReturn(row());
        PaperEntity other = mock(PaperEntity.class);
        when(other.getId()).thenReturn(paper);
        when(other.getProjectId()).thenReturn(UUID.randomUUID());
        when(repository.paper(project, paper)).thenReturn(other);

        assertThatThrownBy(() -> service.get(actor, project, build))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void buildDetailReturnsOrderedDurableStageHistory() {
        member(ProjectStatus.ACTIVE, List.of("PROJECT_VIEW", "GRAPH_VIEW"));
        when(repository.find(project, build)).thenReturn(row());
        OffsetDateTime queued = OffsetDateTime.parse("2026-12-01T00:00:00Z");
        OffsetDateTime running = queued.plusSeconds(2);
        when(repository.stageHistory(project, build))
                .thenReturn(
                        List.of(
                                new Object[] {"QUEUED", queued},
                                new Object[] {"RUNNING", running}));

        var result = service.get(actor, project, build);

        assertThat(result.stageHistory())
                .extracting(GraphBuildQueryService.Stage::status)
                .containsExactly("QUEUED", "RUNNING");
    }

    @Test
    void archivedProjectBuildRemainsReadable() {
        member(ProjectStatus.ARCHIVED, List.of("PROJECT_VIEW", "GRAPH_VIEW"));
        when(repository.active(project)).thenReturn(row());
        assertThat(service.active(actor, project).active()).isTrue();
    }

    @Test
    void inactiveSuccessfulBuildIsExposedAsSuperseded() {
        member(ProjectStatus.ACTIVE, List.of("PROJECT_VIEW", "GRAPH_VIEW"));
        Object[] historical = row();
        historical[8] = false;
        when(repository.find(project, build)).thenReturn(historical);

        var result = service.get(actor, project, build);

        assertThat(result.status()).isEqualTo("SUPERSEDED");
        assertThat(result.active()).isFalse();
    }

    @Test
    void missingGraphPermissionDeniesBeforeQuery() {
        member(ProjectStatus.ACTIVE, List.of("PROJECT_VIEW"));
        assertThatThrownBy(() -> service.get(actor, project, build))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(repository);
    }

    @Test
    void missingProjectViewDeniesBeforeQuery() {
        member(ProjectStatus.ACTIVE, List.of("GRAPH_VIEW"));
        assertThatThrownBy(() -> service.get(actor, project, build))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(repository);
    }

    @Test
    void recycledProjectBuildIsNotReadable() {
        member(ProjectStatus.RECYCLE_BIN, List.of("PROJECT_VIEW", "GRAPH_VIEW"));
        assertThatThrownBy(() -> service.active(actor, project)).isInstanceOf(ApiException.class);
        verifyNoInteractions(repository);
    }

    @Test
    void inactiveAccountDeniesBeforeProjectLookup() {
        assertThatThrownBy(() -> service.get(actor, project, build))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(projects, repository);
    }

    @Test
    void absentActiveBuildIsNotFound() {
        member(ProjectStatus.ACTIVE, List.of("PROJECT_VIEW", "GRAPH_VIEW"));
        assertThatThrownBy(() -> service.active(actor, project)).isInstanceOf(ApiException.class);
    }

    @Test
    void listUsesContractPageEnvelope() {
        member(ProjectStatus.ACTIVE, List.of("PROJECT_VIEW", "GRAPH_VIEW"));
        when(repository.count(project)).thenReturn(1L);
        when(repository.list(project, 0, 20))
                .thenReturn(java.util.Collections.singletonList(row()));
        var page = service.list(actor, project, 0, 20);
        assertThat(page.items()).hasSize(1);
        assertThat(page.page().totalElements()).isEqualTo(1L);
    }

    @Test
    void emptyListHasContractPageMetadata() {
        member(ProjectStatus.ACTIVE, List.of("PROJECT_VIEW", "GRAPH_VIEW"));
        var page = service.list(actor, project, 0, 20);
        assertThat(page.items()).isEmpty();
        assertThat(page.page().totalPages()).isZero();
        assertThat(page.page().last()).isTrue();
    }

    @Test
    void corruptStoredManifestFailsClosed() {
        member(ProjectStatus.ACTIVE, List.of("PROJECT_VIEW", "GRAPH_VIEW"));
        Object[] broken = row();
        broken[11] = "{}";
        when(repository.find(project, build)).thenReturn(broken);
        assertThatThrownBy(() -> service.get(actor, project, build))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void optionalMetadataIsOmittedWhenAbsent() throws Exception {
        member(ProjectStatus.ACTIVE, List.of("PROJECT_VIEW", "GRAPH_VIEW"));
        Object[] candidate = row();
        candidate[4] = null;
        candidate[7] = null;
        candidate[9] = null;
        candidate[8] = false;
        candidate[6] = "QUEUED";
        when(repository.find(project, build)).thenReturn(candidate);
        var json =
                new ObjectMapper()
                        .findAndRegisterModules()
                        .writeValueAsString(service.get(actor, project, build));
        assertThat(json).contains("\"status\":\"QUEUED\"");
        assertThat(json).doesNotContain("graphSchemaVersion", "qualitySummary", "activatedAt");
    }

    private void member(ProjectStatus status, List<String> permissions) {
        when(identities.isActive(actor)).thenReturn(true);
        var membership =
                new ProjectService.MembershipView(
                        UUID.randomUUID(),
                        project,
                        actor,
                        ProjectRole.RESEARCHER,
                        MemberStatus.ACTIVE,
                        permissions,
                        null,
                        null);
        when(projects.getProject(actor, project))
                .thenReturn(
                        new ProjectService.ProjectView(
                                project,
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

    private Object[] row() {
        return new Object[] {
            build,
            project,
            UUID.randomUUID(),
            1,
            null,
            "pipeline-v1",
            "ACTIVE",
            "{\"ready\":true}",
            true,
            OffsetDateTime.now(),
            OffsetDateTime.now(),
            "[{\"paperId\":\""
                    + paper
                    + "\",\"sourceId\":\""
                    + UUID.randomUUID()
                    + "\",\"sha256\":\""
                    + "a".repeat(64)
                    + "\",\"processing\":{\"runId\":\""
                    + UUID.randomUUID()
                    + "\",\"configId\":\"parse-v1\"}}]"
        };
    }
}
