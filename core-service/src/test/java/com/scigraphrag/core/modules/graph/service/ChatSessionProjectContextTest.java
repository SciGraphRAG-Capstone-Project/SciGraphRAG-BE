package com.scigraphrag.core.modules.graph.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.modules.graph.service.impl.ChatSessionJpaRepository;
import com.scigraphrag.core.modules.paper.service.PaperLibraryService;
import com.scigraphrag.core.modules.project.service.ProjectService;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ChatSessionProjectContextTest {
    @Test
    void projectModeIncludesLinkedPapersOutsideActiveBuild() {
        UUID actorId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID buildId = UUID.randomUUID();
        UUID usedId = UUID.randomUUID();
        UUID unusedId = UUID.randomUUID();
        var papers = mock(PaperLibraryService.class);
        var builds = mock(GraphBuildQueryService.class);
        var processing = mock(GraphProcessingInputRepository.class);
        var projects = mock(ProjectService.class);
        var project = mock(ProjectService.ProjectView.class);
        var build = mock(GraphBuildQueryService.Build.class);
        when(projects.getProject(actorId, projectId)).thenReturn(project);
        when(project.name()).thenReturn("GraphRAG");
        when(builds.get(actorId, projectId, buildId)).thenReturn(build);
        when(build.paperIds()).thenReturn(List.of(usedId));
        when(build.buildNumber()).thenReturn(3);
        var paperPage =
                new PaperLibraryService.Page(
                        List.of(entry(usedId, "Used paper"), entry(unusedId, "Unused paper")),
                        new PaperLibraryService.PageMetadata(0, 100, 2, 1, true, true));
        when(papers.list(eq(actorId), eq(projectId), eq(0), eq(100), any())).thenReturn(paperPage);
        when(processing.latestLinked(projectId, usedId))
                .thenReturn(
                        new GraphProcessingInputRepository.ProcessingInput(
                                UUID.randomUUID(),
                                "config",
                                "parse",
                                "a".repeat(64),
                                "chunk",
                                "b".repeat(64)));
        var service =
                new ChatSessionService(
                        mock(GraphAccessService.class),
                        mock(ChatSessionJpaRepository.class),
                        mock(ResearchResultService.class),
                        builds,
                        papers,
                        processing,
                        projects,
                        new ObjectMapper(),
                        Clock.systemUTC());

        Map<String, Object> context = service.projectContext(actorId, projectId, buildId);

        assertThat(context.get("paperCount")).isEqualTo(2);
        assertThat(context.get("activeBuildPaperCount")).isEqualTo(1);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> sources = (List<Map<String, Object>>) context.get("papers");
        assertThat(sources)
                .extracting(source -> source.get("title"))
                .containsExactly("Used paper", "Unused paper");
        assertThat(sources.get(0))
                .containsEntry("inActiveBuild", true)
                .containsEntry("chunkArtifactKey", "chunk");
        assertThat(sources.get(1))
                .containsEntry("inActiveBuild", false)
                .doesNotContainKey("chunkArtifactKey");
    }

    private static PaperLibraryService.Entry entry(UUID id, String title) {
        var paper = mock(PaperLibraryService.Paper.class);
        var provenance = mock(PaperLibraryService.Provenance.class);
        when(paper.id()).thenReturn(id);
        when(paper.title()).thenReturn(title);
        when(provenance.metadataSnapshot()).thenReturn(Map.of());
        var entry = mock(PaperLibraryService.Entry.class);
        when(entry.paper()).thenReturn(paper);
        when(entry.provenance()).thenReturn(provenance);
        when(entry.status()).thenReturn("READY");
        return entry;
    }
}
