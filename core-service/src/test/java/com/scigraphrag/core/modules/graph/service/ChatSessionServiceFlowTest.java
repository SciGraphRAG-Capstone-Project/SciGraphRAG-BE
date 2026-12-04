package com.scigraphrag.core.modules.graph.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.authorization.enums.ProjectPermissionCode;
import com.scigraphrag.core.modules.graph.dto.request.CreateChatSessionRequest;
import com.scigraphrag.core.modules.graph.dto.request.SendChatMessageRequest;
import com.scigraphrag.core.modules.graph.service.impl.ChatSessionJpaRepository;
import com.scigraphrag.core.modules.paper.service.PaperLibraryService;
import com.scigraphrag.core.modules.project.service.ProjectService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ChatSessionServiceFlowTest {
    private final UUID actorId = UUID.randomUUID();
    private final UUID projectId = UUID.randomUUID();
    private final UUID memberId = UUID.randomUUID();
    private final UUID buildId = UUID.randomUUID();
    private final UUID sessionId = UUID.randomUUID();
    private final Instant now = Instant.parse("2026-12-01T00:00:00Z");
    private GraphAccessService access;
    private ChatSessionJpaRepository repository;
    private ResearchResultService research;
    private ChatSessionService service;

    @BeforeEach
    void setUp() {
        access = mock(GraphAccessService.class);
        repository = mock(ChatSessionJpaRepository.class);
        research = mock(ResearchResultService.class);
        when(access.require(actorId, projectId, ProjectPermissionCode.GRAPH_QA, false))
                .thenReturn(new GraphAccessService.Access(actorId, projectId, memberId, buildId));
        service =
                new ChatSessionService(
                        access,
                        repository,
                        research,
                        mock(GraphBuildQueryService.class),
                        mock(PaperLibraryService.class),
                        mock(GraphProcessingInputRepository.class),
                        mock(ProjectService.class),
                        new ObjectMapper(),
                        Clock.fixed(now, ZoneOffset.UTC));
    }

    @Test
    void createsDefaultAndTrimmedTitles() {
        for (String input : new String[] {null, "  ", "  Research notes  "}) {
            String expected = input == null || input.isBlank() ? "New research chat" : input.trim();
            when(repository.create(
                            any(),
                            eq(projectId),
                            eq(buildId),
                            eq(memberId),
                            eq(expected),
                            isNull(),
                            eq(now)))
                    .thenAnswer(call -> session(call.getArgument(0), buildId, "ACTIVE", expected));
            var created = service.create(actorId, projectId, new CreateChatSessionRequest(input));
            assertThat(created.title()).isEqualTo(expected);
            assertThat(created.readOnly()).isFalse();
            assertThat(created.messageCount()).isZero();
        }
    }

    @Test
    void rejectsUnknownSession() {
        assertThatThrownBy(() -> service.get(actorId, projectId, sessionId))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode())
                                        .isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));
    }

    @Test
    void exposesArchivedAndOldBuildSessionsAsReadOnly() {
        when(repository.list(projectId, memberId))
                .thenReturn(
                        List.of(
                                session(UUID.randomUUID(), buildId, "ARCHIVED", "Archived"),
                                session(
                                        UUID.randomUUID(),
                                        UUID.randomUUID(),
                                        "ACTIVE",
                                        "Old build")));
        var sessions = service.list(actorId, projectId);
        assertThat(sessions).hasSize(2).allMatch(ChatSessionService.SessionView::readOnly);
    }

    @Test
    void rejectsMessageOnOldBuild() {
        when(repository.get(projectId, memberId, sessionId))
                .thenReturn(session(sessionId, UUID.randomUUID(), "ACTIVE", "Old build"));
        assertThatThrownBy(() -> send())
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode())
                                        .isEqualTo(ErrorCode.BUILD_VERSION_CONFLICT));
        verify(repository, never()).reserveUserMessage(any(), anyString(), any());
    }

    @Test
    void rejectsMessageOnArchivedSession() {
        when(repository.get(projectId, memberId, sessionId))
                .thenReturn(session(sessionId, buildId, "ARCHIVED", "Archived"));
        assertThatThrownBy(() -> send())
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode())
                                        .isEqualTo(ErrorCode.INVALID_STATE_TRANSITION));
        verify(repository, never()).reserveUserMessage(any(), anyString(), any());
    }

    @Test
    void rejectsConcurrentMessageWithoutCallingProvider() {
        when(repository.get(projectId, memberId, sessionId))
                .thenReturn(session(sessionId, buildId, "ACTIVE", "Research"));
        when(repository.reserveUserMessage(sessionId, "Follow up", now))
                .thenThrow(new IllegalStateException("busy"));
        assertThatThrownBy(() -> send())
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode())
                                        .isEqualTo(ErrorCode.INVALID_STATE_TRANSITION));
    }

    @Test
    void forwardsUniqueStoredEvidenceAndUsesSupportedFallbackAnswer() throws Exception {
        UUID claimId = UUID.randomUUID();
        UUID resultId = UUID.randomUUID();
        var stored =
                new ChatSessionJpaRepository.Message(
                        UUID.randomUUID(),
                        1,
                        "ASSISTANT",
                        "Earlier answer",
                        resultId,
                        "{\"evidencePaths\":[null,{\"other\":1},{\"claimId\":\""
                                + claimId
                                + "\"},{\"claimId\":\""
                                + claimId
                                + "\"}]}",
                        now);
        var pending =
                new ChatSessionJpaRepository.Message(
                        UUID.randomUUID(), 2, "USER", "Follow up", null, null, now);
        when(repository.get(projectId, memberId, sessionId))
                .thenReturn(session(sessionId, buildId, "ACTIVE", "Research"));
        when(repository.reserveUserMessage(sessionId, "Follow up", now)).thenReturn(pending);
        when(repository.messages(sessionId)).thenReturn(List.of(stored, pending));
        when(research.ask(
                        eq(actorId),
                        eq(projectId),
                        any(),
                        eq("key"),
                        any(),
                        anyList(),
                        eq("GRAPH"),
                        anyMap(),
                        eq("Follow up")))
                .thenReturn(
                        new ObjectMapper()
                                .readTree(
                                        "{\"buildId\":\""
                                                + buildId
                                                + "\",\"resultId\":\""
                                                + resultId
                                                + "\"}"));

        var view = send();

        assertThat(view.messages()).hasSize(2);
        verify(research)
                .ask(
                        eq(actorId),
                        eq(projectId),
                        any(),
                        eq("key"),
                        any(),
                        argThat(
                                paths ->
                                        paths.size() == 1
                                                && claimId.toString()
                                                        .equals(paths.getFirst().get("claimId"))),
                        eq("GRAPH"),
                        anyMap(),
                        eq("Follow up"));
        verify(repository)
                .completeAssistant(
                        eq(sessionId),
                        contains("directly supported evidence"),
                        eq(resultId),
                        eq("Follow up"),
                        eq(now));
    }

    @Test
    void releasesPendingMessageWhenStoredEvidenceIsCorrupt() {
        var stored =
                new ChatSessionJpaRepository.Message(
                        UUID.randomUUID(),
                        1,
                        "ASSISTANT",
                        "Earlier answer",
                        UUID.randomUUID(),
                        "{invalid",
                        now);
        var pending =
                new ChatSessionJpaRepository.Message(
                        UUID.randomUUID(), 2, "USER", "Follow up", null, null, now);
        when(repository.get(projectId, memberId, sessionId))
                .thenReturn(session(sessionId, buildId, "ACTIVE", "Research"));
        when(repository.reserveUserMessage(sessionId, "Follow up", now)).thenReturn(pending);
        when(repository.messages(sessionId)).thenReturn(List.of(stored, pending));

        assertThatThrownBy(this::send)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Stored chat evidence is invalid");
        verify(repository).release(sessionId, pending.id(), now);
        verifyNoInteractions(research);
    }

    private ChatSessionService.SessionView send() {
        return service.send(
                actorId,
                projectId,
                UUID.randomUUID(),
                sessionId,
                "key",
                new SendChatMessageRequest(" Follow up ", "GRAPH"));
    }

    private ChatSessionJpaRepository.Session session(
            UUID id, UUID build, String status, String title) {
        return new ChatSessionJpaRepository.Session(
                id, projectId, build, 1, title, status, null, false, 0, now, now);
    }
}
