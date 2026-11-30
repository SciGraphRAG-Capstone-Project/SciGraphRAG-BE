package com.scigraphrag.core.modules.graph.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.config.graph.GraphResearchProperties;
import com.scigraphrag.core.integration.ai.client.AiGraphClient;
import com.scigraphrag.core.integration.ai.dto.AiGraphDtos.Envelope;
import com.scigraphrag.core.modules.authorization.enums.ProjectPermissionCode;
import com.scigraphrag.core.modules.graph.dto.request.GraphQaRequest;
import com.scigraphrag.core.modules.graph.dto.request.HiddenPathOverviewRequest;
import com.scigraphrag.core.modules.graph.dto.request.HiddenPathRequest;
import com.scigraphrag.core.modules.graph.service.impl.ResearchResultJpaRepository;
import com.scigraphrag.core.modules.paper.service.PaperLibraryService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ResearchResultServiceTest {
    @Mock private GraphAccessService access;
    @Mock private ResearchResultJpaRepository repository;
    @Mock private AiGraphClient client;
    @Mock private PaperLibraryService papers;
    private final ObjectMapper mapper = new ObjectMapper();
    private ResearchResultService service;

    private final UUID userId = UUID.randomUUID();
    private final UUID projectId = UUID.randomUUID();
    private final UUID memberId = UUID.randomUUID();
    private final UUID buildId = UUID.randomUUID();
    private final UUID correlationId = UUID.randomUUID();
    private final Instant now = Instant.parse("2026-11-27T00:00:00Z");

    @BeforeEach
    void setUp() {
        service =
                new ResearchResultService(
                        access,
                        repository,
                        client,
                        new GraphResearchProperties(Duration.ofHours(24), 4, 20, 100),
                        papers,
                        mapper,
                        Clock.fixed(now, ZoneOffset.UTC));
    }

    @Test
    void qaPersistsCompatibleResultAndReplaysCompletedSnapshot() throws Exception {
        when(access.require(userId, projectId, ProjectPermissionCode.GRAPH_QA, false))
                .thenReturn(new GraphAccessService.Access(userId, projectId, memberId, buildId));
        UUID resultId = UUID.randomUUID();
        when(repository.reserve(
                        any(),
                        any(),
                        any(),
                        any(),
                        anyString(),
                        anyString(),
                        anyString(),
                        any(),
                        any()))
                .thenAnswer(
                        call ->
                                new ResearchResultJpaRepository.Reservation(
                                        snapshot(resultId, call.getArgument(6), "PENDING", null),
                                        true));
        when(client.qa(any()))
                .thenReturn(
                        new Envelope(
                                200,
                                "ok",
                                mapper.readTree(
                                        "{\"resultId\":\""
                                                + resultId
                                                + "\",\"buildId\":\""
                                                + buildId
                                                + "\",\"outcome\":\"INSUFFICIENT_EVIDENCE\",\"citations\":[]}")));
        when(repository.complete(any(), anyString(), anyString(), any()))
                .thenAnswer(
                        call ->
                                snapshot(
                                        resultId,
                                        "unused-after-reservation",
                                        "COMPLETED",
                                        call.getArgument(1)));

        var result =
                service.ask(
                        userId,
                        projectId,
                        correlationId,
                        "qa-key-0001",
                        new GraphQaRequest("What is known?", null, null));

        assertThat(result.path("resultId").asText()).isEqualTo(resultId.toString());
        verify(repository).complete(any(), anyString(), anyString(), any());
    }

    @Test
    void hiddenPathRejectsConfiguredBoundBeforeProviderCall() {
        when(access.require(
                        userId, projectId, ProjectPermissionCode.GRAPH_HIDDEN_PATH_DISCOVER, false))
                .thenReturn(new GraphAccessService.Access(userId, projectId, memberId, buildId));

        assertThatThrownBy(
                        () ->
                                service.hiddenPaths(
                                        userId,
                                        projectId,
                                        correlationId,
                                        "path-key-001",
                                        new HiddenPathRequest(
                                                UUID.randomUUID(), UUID.randomUUID(), 5, null)))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode())
                                        .isEqualTo(ErrorCode.VALIDATION_ERROR));
        verify(client, never()).hiddenPaths(any());
    }

    @Test
    void hiddenPathOverviewRejectsConfiguredBoundBeforeProviderCall() {
        when(access.require(
                        userId, projectId, ProjectPermissionCode.GRAPH_HIDDEN_PATH_DISCOVER, false))
                .thenReturn(new GraphAccessService.Access(userId, projectId, memberId, buildId));

        assertThatThrownBy(
                        () ->
                                service.hiddenPathOverview(
                                        userId,
                                        projectId,
                                        correlationId,
                                        "overview-key-001",
                                        new HiddenPathOverviewRequest(5, null)))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode())
                                        .isEqualTo(ErrorCode.VALIDATION_ERROR));
        verify(client, never()).hiddenPathOverview(any());
    }

    @Test
    void qaReplaysCompletedSnapshotWithoutSecondProviderCall() {
        when(access.require(userId, projectId, ProjectPermissionCode.GRAPH_QA, false))
                .thenReturn(new GraphAccessService.Access(userId, projectId, memberId, buildId));
        UUID resultId = UUID.randomUUID();
        String payload =
                "{\"resultId\":\""
                        + resultId
                        + "\",\"buildId\":\""
                        + buildId
                        + "\",\"outcome\":\"INSUFFICIENT_EVIDENCE\",\"citations\":[]}";
        when(repository.reserve(
                        any(),
                        any(),
                        any(),
                        any(),
                        anyString(),
                        anyString(),
                        anyString(),
                        any(),
                        any()))
                .thenAnswer(
                        call ->
                                new ResearchResultJpaRepository.Reservation(
                                        snapshot(
                                                resultId,
                                                call.getArgument(6),
                                                "COMPLETED",
                                                payload),
                                        false));

        var result =
                service.ask(
                        userId,
                        projectId,
                        correlationId,
                        "qa-key-replay",
                        new GraphQaRequest("What is known?", null, null));

        assertThat(result.path("resultId").asText()).isEqualTo(resultId.toString());
        verify(client, never()).qa(any());
    }

    @Test
    void rejectsInProgressDuplicateAndDoesNotCallProvider() {
        when(access.require(userId, projectId, ProjectPermissionCode.GRAPH_QA, false))
                .thenReturn(new GraphAccessService.Access(userId, projectId, memberId, buildId));
        when(repository.reserve(
                        any(),
                        any(),
                        any(),
                        any(),
                        anyString(),
                        anyString(),
                        anyString(),
                        any(),
                        any()))
                .thenAnswer(
                        call ->
                                new ResearchResultJpaRepository.Reservation(
                                        snapshot(
                                                UUID.randomUUID(),
                                                call.getArgument(6),
                                                "PENDING",
                                                null),
                                        false));

        assertThatThrownBy(
                        () ->
                                service.ask(
                                        userId,
                                        projectId,
                                        correlationId,
                                        "qa-key-progress",
                                        new GraphQaRequest("What is known?", null, null)))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode())
                                        .isEqualTo(ErrorCode.IDEMPOTENCY_CONFLICT));
        verify(client, never()).qa(any());
    }

    @Test
    void incompatibleProviderResultFailsReservationTruthfully() throws Exception {
        when(access.require(userId, projectId, ProjectPermissionCode.GRAPH_QA, false))
                .thenReturn(new GraphAccessService.Access(userId, projectId, memberId, buildId));
        UUID resultId = UUID.randomUUID();
        when(repository.reserve(
                        any(),
                        any(),
                        any(),
                        any(),
                        anyString(),
                        anyString(),
                        anyString(),
                        any(),
                        any()))
                .thenAnswer(
                        call ->
                                new ResearchResultJpaRepository.Reservation(
                                        snapshot(resultId, call.getArgument(6), "PENDING", null),
                                        true));
        when(client.qa(any()))
                .thenReturn(
                        new Envelope(
                                200,
                                "ok",
                                mapper.readTree(
                                        "{\"resultId\":\""
                                                + UUID.randomUUID()
                                                + "\",\"buildId\":\""
                                                + buildId
                                                + "\",\"outcome\":\"ANSWERED\",\"citations\":[]}")));

        assertThatThrownBy(
                        () ->
                                service.ask(
                                        userId,
                                        projectId,
                                        correlationId,
                                        "qa-key-invalid",
                                        new GraphQaRequest("What is known?", null, null)))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode())
                                        .isEqualTo(ErrorCode.AI_SERVICE_UNAVAILABLE));
        verify(repository, times(1)).fail(resultId, "AI_PROVIDER_FAILURE", now);
    }

    private ResearchResultJpaRepository.Snapshot snapshot(
            UUID id, String requestHash, String status, String payload) {
        return new ResearchResultJpaRepository.Snapshot(
                id,
                projectId,
                buildId,
                memberId,
                "SCIENTIFIC_QA",
                "qa-key-0001",
                requestHash,
                status,
                payload,
                payload == null ? null : "b".repeat(64),
                null,
                now);
    }
}
