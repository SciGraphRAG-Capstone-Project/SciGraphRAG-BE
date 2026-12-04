package com.scigraphrag.core.modules.graph.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import com.scigraphrag.core.modules.paper.entity.PaperEntity;
import com.scigraphrag.core.modules.paper.entity.PaperSourceEntity;
import com.scigraphrag.core.modules.paper.entity.ProjectPaperEntity;
import com.scigraphrag.core.modules.paper.repository.PaperLibraryRepository;
import com.scigraphrag.core.modules.project.enums.MemberStatus;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import com.scigraphrag.core.modules.project.enums.ProjectStatus;
import com.scigraphrag.core.modules.project.service.ProjectService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class GraphBuildInputServiceTest {
    private final ProjectService projects = mock(ProjectService.class);
    private final IdentityDirectoryService identities = mock(IdentityDirectoryService.class);
    private final PaperLibraryRepository papers = mock(PaperLibraryRepository.class);
    private final GraphProcessingInputRepository processing =
            mock(GraphProcessingInputRepository.class);
    private final GraphBuildInputService service =
            new GraphBuildInputService(projects, identities, papers, processing);
    private final UUID actor = UUID.randomUUID();
    private final UUID project = UUID.randomUUID();
    private final UUID paperId = UUID.randomUUID();

    @Test
    void ownerFreezesCurrentSourceOccurrence() {
        owner();
        var occurrence = mock(ProjectPaperEntity.class);
        var paper = mock(PaperEntity.class);
        var source = mock(PaperSourceEntity.class);
        UUID occurrenceId = UUID.randomUUID();
        UUID sourceId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        String hash = "a".repeat(64);
        when(occurrence.isLinked()).thenReturn(true);
        when(occurrence.getStatus()).thenReturn("READY");
        when(occurrence.getId()).thenReturn(occurrenceId);
        when(occurrence.getProjectId()).thenReturn(project);
        when(occurrence.getPaperId()).thenReturn(paperId);
        when(occurrence.getSourceId()).thenReturn(sourceId);
        when(paper.getProjectId()).thenReturn(project);
        when(paper.getContentSha256()).thenReturn(hash);
        when(source.getProjectId()).thenReturn(project);
        when(source.getPaperId()).thenReturn(paperId);
        when(source.getId()).thenReturn(sourceId);
        when(source.getIngestionRunId()).thenReturn(runId);
        when(source.getFinalObjectKey()).thenReturn("papers/source.pdf");
        when(source.getSha256()).thenReturn(hash);
        when(papers.find(project, paperId)).thenReturn(new Object[] {occurrence, paper, source});
        var processed =
                new GraphProcessingInputRepository.ProcessingInput(
                        UUID.randomUUID(), "config-1", "parse.json", hash, "chunks.json", hash);
        when(processing.latest(project, paperId, sourceId, hash)).thenReturn(processed);

        assertThat(service.prepare(actor, project, List.of(paperId)))
                .containsExactly(
                        new GraphBuildInputService.SourceInput(
                                occurrenceId,
                                paperId,
                                sourceId,
                                runId,
                                "papers/source.pdf",
                                hash,
                                processed));
    }

    @Test
    void partialProcessingWithUsableArtifactsIsBuildReady() {
        owner();
        var occurrence = mock(ProjectPaperEntity.class);
        var paper = mock(PaperEntity.class);
        var source = mock(PaperSourceEntity.class);
        UUID occurrenceId = UUID.randomUUID();
        UUID sourceId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        String hash = "a".repeat(64);
        when(occurrence.isLinked()).thenReturn(true);
        when(occurrence.getStatus()).thenReturn("PARTIAL");
        when(occurrence.getId()).thenReturn(occurrenceId);
        when(occurrence.getProjectId()).thenReturn(project);
        when(occurrence.getPaperId()).thenReturn(paperId);
        when(occurrence.getSourceId()).thenReturn(sourceId);
        when(paper.getProjectId()).thenReturn(project);
        when(paper.getContentSha256()).thenReturn(hash);
        when(source.getProjectId()).thenReturn(project);
        when(source.getPaperId()).thenReturn(paperId);
        when(source.getId()).thenReturn(sourceId);
        when(source.getIngestionRunId()).thenReturn(runId);
        when(source.getFinalObjectKey()).thenReturn("papers/source.pdf");
        when(source.getSha256()).thenReturn(hash);
        when(papers.find(project, paperId)).thenReturn(new Object[] {occurrence, paper, source});
        var processed =
                new GraphProcessingInputRepository.ProcessingInput(
                        UUID.randomUUID(), "config-1", "parse.json", hash, "chunks.json", hash);
        when(processing.latest(project, paperId, sourceId, hash)).thenReturn(processed);

        assertThat(service.prepare(actor, project, List.of(paperId))).hasSize(1);
    }

    @Test
    void nonOwnerCannotReadSelectedPaper() {
        access(ProjectRole.RESEARCHER);
        assertThatThrownBy(() -> service.prepare(actor, project, List.of(paperId)))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(papers);
    }

    @Test
    void missingCurrentOccurrenceFailsClosed() {
        owner();
        assertThatThrownBy(() -> service.prepare(actor, project, List.of(paperId)))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void missingProcessingArtifactFailsClosed() {
        owner();
        var occurrence = mock(ProjectPaperEntity.class);
        var paper = mock(PaperEntity.class);
        var source = mock(PaperSourceEntity.class);
        UUID sourceId = UUID.randomUUID();
        String hash = "a".repeat(64);
        when(occurrence.isLinked()).thenReturn(true);
        when(occurrence.getStatus()).thenReturn("READY");
        when(occurrence.getProjectId()).thenReturn(project);
        when(occurrence.getPaperId()).thenReturn(paperId);
        when(occurrence.getSourceId()).thenReturn(sourceId);
        when(paper.getProjectId()).thenReturn(project);
        when(paper.getContentSha256()).thenReturn(hash);
        when(source.getProjectId()).thenReturn(project);
        when(source.getPaperId()).thenReturn(paperId);
        when(source.getId()).thenReturn(sourceId);
        when(source.getSha256()).thenReturn(hash);
        when(papers.find(project, paperId)).thenReturn(new Object[] {occurrence, paper, source});

        assertThatThrownBy(() -> service.prepare(actor, project, List.of(paperId)))
                .isInstanceOf(ApiException.class);
        verify(processing).latest(project, paperId, sourceId, hash);
    }

    @Test
    void duplicateSelectionFailsBeforeReadingLibrary() {
        owner();
        assertThatThrownBy(() -> service.prepare(actor, project, List.of(paperId, paperId)))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(papers);
    }

    @Test
    void emptySelectionFailsBeforeReadingLibrary() {
        owner();
        assertThatThrownBy(() -> service.prepare(actor, project, List.of()))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(papers);
    }

    @Test
    void nullSelectionAndNullPaperIdFailBeforeReadingLibrary() {
        owner();
        assertThatThrownBy(() -> service.prepare(actor, project, null))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(
                        () ->
                                service.prepare(
                                        actor, project, java.util.Arrays.asList(paperId, null)))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(papers);
    }

    @Test
    void rejectsUnlinkedOrUnreadySourceOccurrences() {
        owner();
        ProjectPaperEntity occurrence = mock(ProjectPaperEntity.class);
        PaperEntity paper = mock(PaperEntity.class);
        PaperSourceEntity source = mock(PaperSourceEntity.class);
        UUID sourceId = UUID.randomUUID();
        String hash = "a".repeat(64);
        when(occurrence.isLinked()).thenReturn(false);
        when(occurrence.getStatus()).thenReturn("READY");
        when(occurrence.getProjectId()).thenReturn(project);
        when(occurrence.getPaperId()).thenReturn(paperId);
        when(occurrence.getSourceId()).thenReturn(sourceId);
        when(paper.getProjectId()).thenReturn(project);
        when(paper.getContentSha256()).thenReturn(hash);
        when(source.getProjectId()).thenReturn(project);
        when(source.getPaperId()).thenReturn(paperId);
        when(source.getId()).thenReturn(sourceId);
        when(source.getSha256()).thenReturn(hash);
        when(papers.find(project, paperId)).thenReturn(new Object[] {occurrence, paper, source});

        assertThatThrownBy(() -> service.prepare(actor, project, List.of(paperId)))
                .isInstanceOf(ApiException.class);
        when(occurrence.isLinked()).thenReturn(true);
        when(occurrence.getStatus()).thenReturn("FAILED");
        assertThatThrownBy(() -> service.prepare(actor, project, List.of(paperId)))
                .isInstanceOf(ApiException.class);
        when(occurrence.getStatus()).thenReturn("READY");
        when(occurrence.getProjectId()).thenReturn(UUID.randomUUID());
        assertThatThrownBy(() -> service.prepare(actor, project, List.of(paperId)))
                .isInstanceOf(ApiException.class);
        when(occurrence.getProjectId()).thenReturn(project);
        when(source.getProjectId()).thenReturn(UUID.randomUUID());
        assertThatThrownBy(() -> service.prepare(actor, project, List.of(paperId)))
                .isInstanceOf(ApiException.class);
        when(source.getProjectId()).thenReturn(project);
        when(source.getPaperId()).thenReturn(UUID.randomUUID());
        assertThatThrownBy(() -> service.prepare(actor, project, List.of(paperId)))
                .isInstanceOf(ApiException.class);
        when(source.getPaperId()).thenReturn(paperId);
        when(source.getSha256()).thenReturn("b".repeat(64));
        assertThatThrownBy(() -> service.prepare(actor, project, List.of(paperId)))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(processing);
    }

    @Test
    void authorizesOnlyActiveOwnerWithBuildPermission() {
        assertThatThrownBy(() -> service.authorize(actor, project))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(projects, papers);

        when(identities.isActive(actor)).thenReturn(true);
        when(projects.getProject(actor, project))
                .thenReturn(projectView(ProjectStatus.ACTIVE, null));
        assertThatThrownBy(() -> service.authorize(actor, project))
                .isInstanceOf(ApiException.class);

        var ownerWithoutPermission =
                new ProjectService.MembershipView(
                        UUID.randomUUID(),
                        project,
                        actor,
                        ProjectRole.OWNER,
                        MemberStatus.ACTIVE,
                        List.of("PROJECT_VIEW"),
                        null,
                        null);
        when(projects.getProject(actor, project))
                .thenReturn(projectView(ProjectStatus.ACTIVE, ownerWithoutPermission));
        assertThatThrownBy(() -> service.authorize(actor, project))
                .isInstanceOf(ApiException.class);

        var owner =
                new ProjectService.MembershipView(
                        UUID.randomUUID(),
                        project,
                        actor,
                        ProjectRole.OWNER,
                        MemberStatus.ACTIVE,
                        List.of("PROJECT_VIEW", "GRAPH_BUILD_INITIATE"),
                        null,
                        null);
        when(projects.getProject(actor, project))
                .thenReturn(projectView(ProjectStatus.ARCHIVED, owner));
        assertThatThrownBy(() -> service.authorize(actor, project))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(papers, processing);
    }

    private ProjectService.ProjectView projectView(
            ProjectStatus status, ProjectService.MembershipView member) {
        return new ProjectService.ProjectView(
                project, "Research", null, status, actor, member, null, null, null, null);
    }

    private void owner() {
        access(ProjectRole.OWNER);
    }

    private void access(ProjectRole role) {
        when(identities.isActive(actor)).thenReturn(true);
        var membership =
                new ProjectService.MembershipView(
                        UUID.randomUUID(),
                        project,
                        actor,
                        role,
                        MemberStatus.ACTIVE,
                        List.of("PROJECT_VIEW", "GRAPH_BUILD_INITIATE"),
                        null,
                        null);
        when(projects.getProject(actor, project))
                .thenReturn(
                        new ProjectService.ProjectView(
                                project,
                                "Research",
                                null,
                                ProjectStatus.ACTIVE,
                                UUID.randomUUID(),
                                membership,
                                null,
                                null,
                                null,
                                null));
    }
}
