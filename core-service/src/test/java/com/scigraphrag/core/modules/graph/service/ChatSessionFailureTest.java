package com.scigraphrag.core.modules.graph.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.modules.authorization.enums.ProjectPermissionCode;
import com.scigraphrag.core.modules.graph.dto.request.SendChatMessageRequest;
import com.scigraphrag.core.modules.graph.service.impl.ChatSessionJpaRepository;
import com.scigraphrag.core.modules.paper.service.PaperLibraryService;
import com.scigraphrag.core.modules.project.service.ProjectService;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ChatSessionFailureTest {
    @Test
    void failedAnswerReleasesOnlyItsPendingQuestion() {
        UUID actorId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID memberId = UUID.randomUUID();
        UUID buildId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        UUID messageId = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-01T00:00:00Z");
        var access = mock(GraphAccessService.class);
        var repository = mock(ChatSessionJpaRepository.class);
        var research = mock(ResearchResultService.class);
        var pending =
                new ChatSessionJpaRepository.Message(
                        messageId, 1, "USER", "Find SciNets paths", null, null, now);
        var session =
                new ChatSessionJpaRepository.Session(
                        sessionId,
                        projectId,
                        buildId,
                        5,
                        "Research chat",
                        "ACTIVE",
                        null,
                        false,
                        0,
                        now,
                        now);
        when(access.require(actorId, projectId, ProjectPermissionCode.GRAPH_QA, false))
                .thenReturn(new GraphAccessService.Access(actorId, projectId, memberId, buildId));
        when(repository.get(projectId, memberId, sessionId)).thenReturn(session);
        when(repository.reserveUserMessage(eq(sessionId), anyString(), eq(now)))
                .thenReturn(pending);
        when(repository.messages(sessionId)).thenReturn(List.of(pending));
        when(research.ask(
                        eq(actorId),
                        eq(projectId),
                        any(),
                        eq("send-key"),
                        any(),
                        anyList(),
                        eq("GRAPH"),
                        anyMap(),
                        eq("Find SciNets paths")))
                .thenThrow(new IllegalStateException("Provider failed"));
        var service =
                new ChatSessionService(
                        access,
                        repository,
                        research,
                        mock(GraphBuildQueryService.class),
                        mock(PaperLibraryService.class),
                        mock(GraphProcessingInputRepository.class),
                        mock(ProjectService.class),
                        new ObjectMapper(),
                        Clock.fixed(now, java.time.ZoneOffset.UTC));

        assertThatThrownBy(
                        () ->
                                service.send(
                                        actorId,
                                        projectId,
                                        UUID.randomUUID(),
                                        sessionId,
                                        "send-key",
                                        new SendChatMessageRequest("Find SciNets paths", "GRAPH")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Provider failed");
        verify(repository).release(sessionId, messageId, now);
    }
}
