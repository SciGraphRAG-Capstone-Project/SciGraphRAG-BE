package com.scigraphrag.core.modules.graph.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.integration.ai.client.AiGraphClient;
import com.scigraphrag.core.integration.ai.dto.AiGraphDtos.Envelope;
import com.scigraphrag.core.modules.authorization.enums.ProjectPermissionCode;
import com.scigraphrag.core.modules.graph.dto.request.CurationActionRequest;
import com.scigraphrag.core.modules.graph.dto.request.CurationDecisionRequest;
import com.scigraphrag.core.modules.graph.service.impl.CurationActionJpaRepository;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class CurationServiceTest {
    @Mock private GraphAccessService access;
    @Mock private CurationActionJpaRepository repository;
    @Mock private AiGraphClient client;
    private final ObjectMapper mapper = new ObjectMapper();
    private CurationService service;

    private final UUID userId = UUID.randomUUID();
    private final UUID projectId = UUID.randomUUID();
    private final UUID memberId = UUID.randomUUID();
    private final UUID buildId = UUID.randomUUID();
    private final UUID correlationId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service =
                new CurationService(
                        access,
                        repository,
                        client,
                        mapper,
                        Clock.fixed(Instant.parse("2026-11-27T00:00:00Z"), ZoneOffset.UTC));
    }

    @Test
    void appliesExactAuthorizedActionAndPersistsProviderOutcome() throws Exception {
        when(access.require(userId, projectId, ProjectPermissionCode.GRAPH_CURATE, true))
                .thenReturn(new GraphAccessService.Access(userId, projectId, memberId, buildId));
        UUID actionId = UUID.randomUUID();
        when(repository.reserve(
                        any(),
                        any(),
                        any(),
                        any(),
                        anyString(),
                        any(),
                        any(),
                        anyString(),
                        anyString(),
                        anyString(),
                        any(),
                        any()))
                .thenAnswer(
                        call ->
                                new CurationActionJpaRepository.Reservation(
                                        new CurationActionJpaRepository.Action(
                                                actionId, call.getArgument(9), "VALIDATING"),
                                        true));
        when(client.curate(any()))
                .thenReturn(
                        new Envelope(
                                200,
                                "ok",
                                mapper.readTree(
                                        "{\"actionId\":\""
                                                + actionId
                                                + "\",\"status\":\"APPLIED\"}")));

        var result =
                service.apply(
                        userId,
                        projectId,
                        correlationId,
                        "curation-key-001",
                        new CurationActionRequest(
                                CurationActionRequest.ActionType.ACCEPT_EXISTING_ASSERTION,
                                UUID.randomUUID(),
                                null,
                                "Evidence was reviewed"));

        assertThat(result).isEqualTo(new CurationService.Result(actionId, "APPLIED"));
        verify(repository).finish(actionId, "APPLIED", Instant.parse("2026-11-27T00:00:00Z"));
    }

    @Test
    void curatorSubmissionIsQueuedWithoutCallingGraphProvider() {
        when(access.require(userId, projectId, ProjectPermissionCode.GRAPH_CURATE, true))
                .thenReturn(
                        new GraphAccessService.Access(
                                userId, projectId, memberId, buildId, ProjectRole.CURATOR));
        UUID actionId = UUID.randomUUID();
        when(repository.reserveRequest(
                        any(),
                        any(),
                        any(),
                        any(),
                        anyString(),
                        any(),
                        any(),
                        anyString(),
                        anyString(),
                        anyString(),
                        anyString(),
                        any(),
                        any()))
                .thenAnswer(
                        call ->
                                new CurationActionJpaRepository.Action(
                                        actionId, call.getArgument(10), "RECORDED"));

        var result =
                service.apply(
                        userId,
                        projectId,
                        correlationId,
                        "curator-request-001",
                        new CurationActionRequest(
                                CurationActionRequest.ActionType.DELETE_EXISTING_ENTITY,
                                UUID.randomUUID(),
                                null,
                                "Duplicate entity"));

        assertThat(result).isEqualTo(new CurationService.Result(actionId, "PENDING_APPROVAL"));
        verify(client, never()).curate(any());
    }

    @Test
    void ownerRejectionDoesNotCallGraphProvider() {
        when(access.require(userId, projectId, ProjectPermissionCode.GRAPH_CURATE, true))
                .thenReturn(new GraphAccessService.Access(userId, projectId, memberId, buildId));
        UUID requestId = UUID.randomUUID();
        var pendingRequest =
                requestRecord(requestId, buildId, "PENDING", "RECORDED", null, null, null);
        var request =
                requestRecord(
                        requestId,
                        buildId,
                        "REJECTED",
                        "RECORDED",
                        memberId,
                        Instant.parse("2026-11-27T00:00:00Z"),
                        "Keep the entity");
        when(repository.find(projectId, requestId)).thenReturn(pendingRequest);
        when(repository.decide(
                        any(), any(), any(), anyString(), any(), anyString(), anyString(), any()))
                .thenReturn(
                        new CurationActionJpaRepository.DecisionReservation(request, true, false));

        var result =
                service.decide(
                        userId,
                        projectId,
                        requestId,
                        correlationId,
                        "owner-decision-001",
                        new CurationDecisionRequest(
                                CurationDecisionRequest.Decision.REJECT, "Keep the entity"));

        assertThat(result).isEqualTo(new CurationService.Result(requestId, "REJECTED"));
        verify(client, never()).curate(any());
    }

    @Test
    void ownerCannotApplyARequestFromAnOlderGraphBuild() {
        when(access.require(userId, projectId, ProjectPermissionCode.GRAPH_CURATE, true))
                .thenReturn(new GraphAccessService.Access(userId, projectId, memberId, buildId));
        UUID requestId = UUID.randomUUID();
        when(repository.find(projectId, requestId))
                .thenReturn(
                        requestRecord(
                                requestId,
                                UUID.randomUUID(),
                                "PENDING",
                                "RECORDED",
                                null,
                                null,
                                null));

        assertThatThrownBy(
                        () ->
                                service.decide(
                                        userId,
                                        projectId,
                                        requestId,
                                        correlationId,
                                        "owner-decision-old-build",
                                        new CurationDecisionRequest(
                                                CurationDecisionRequest.Decision.APPROVE, null)))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode())
                                        .isEqualTo(ErrorCode.INVALID_STATE_TRANSITION));
        verify(repository, never())
                .decide(any(), any(), any(), anyString(), any(), anyString(), anyString(), any());
        verify(client, never()).curate(any());
    }

    @Test
    void mergeRequiresDistinctMergeTargetBeforeProviderCall() {
        when(access.require(userId, projectId, ProjectPermissionCode.GRAPH_CURATE, true))
                .thenReturn(new GraphAccessService.Access(userId, projectId, memberId, buildId));
        UUID targetId = UUID.randomUUID();

        assertThatThrownBy(
                        () ->
                                service.apply(
                                        userId,
                                        projectId,
                                        correlationId,
                                        "curation-key-002",
                                        new CurationActionRequest(
                                                CurationActionRequest.ActionType
                                                        .MERGE_EXISTING_ENTITIES,
                                                targetId,
                                                targetId,
                                                "duplicate")))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode())
                                        .isEqualTo(ErrorCode.VALIDATION_ERROR));
        verify(client, never()).curate(any());
    }

    @Test
    void replaysAppliedActionWithoutProviderCall() {
        when(access.require(userId, projectId, ProjectPermissionCode.GRAPH_CURATE, true))
                .thenReturn(new GraphAccessService.Access(userId, projectId, memberId, buildId));
        UUID actionId = UUID.randomUUID();
        when(repository.reserve(
                        any(),
                        any(),
                        any(),
                        any(),
                        anyString(),
                        any(),
                        any(),
                        anyString(),
                        anyString(),
                        anyString(),
                        any(),
                        any()))
                .thenAnswer(
                        call ->
                                new CurationActionJpaRepository.Reservation(
                                        new CurationActionJpaRepository.Action(
                                                actionId, call.getArgument(9), "APPLIED"),
                                        false));

        var result =
                service.apply(
                        userId,
                        projectId,
                        correlationId,
                        "curation-replay",
                        new CurationActionRequest(
                                CurationActionRequest.ActionType.DELETE_EXISTING_RELATION,
                                UUID.randomUUID(),
                                null,
                                "duplicate relation"));

        assertThat(result).isEqualTo(new CurationService.Result(actionId, "APPLIED"));
        verify(client, never()).curate(any());
    }

    @Test
    void rejectsInProgressActionWithoutProviderCall() {
        when(access.require(userId, projectId, ProjectPermissionCode.GRAPH_CURATE, true))
                .thenReturn(new GraphAccessService.Access(userId, projectId, memberId, buildId));
        when(repository.reserve(
                        any(),
                        any(),
                        any(),
                        any(),
                        anyString(),
                        any(),
                        any(),
                        anyString(),
                        anyString(),
                        anyString(),
                        any(),
                        any()))
                .thenAnswer(
                        call ->
                                new CurationActionJpaRepository.Reservation(
                                        new CurationActionJpaRepository.Action(
                                                UUID.randomUUID(),
                                                call.getArgument(9),
                                                "VALIDATING"),
                                        false));

        assertThatThrownBy(
                        () ->
                                service.apply(
                                        userId,
                                        projectId,
                                        correlationId,
                                        "curation-progress",
                                        new CurationActionRequest(
                                                CurationActionRequest.ActionType
                                                        .DELETE_EXISTING_ENTITY,
                                                UUID.randomUUID(),
                                                null,
                                                "duplicate entity")))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode())
                                        .isEqualTo(ErrorCode.IDEMPOTENCY_CONFLICT));
        verify(client, never()).curate(any());
    }

    @Test
    void incompatibleProviderOutcomeIsPersistedAsFailedApplication() throws Exception {
        when(access.require(userId, projectId, ProjectPermissionCode.GRAPH_CURATE, true))
                .thenReturn(new GraphAccessService.Access(userId, projectId, memberId, buildId));
        UUID actionId = UUID.randomUUID();
        when(repository.reserve(
                        any(),
                        any(),
                        any(),
                        any(),
                        anyString(),
                        any(),
                        any(),
                        anyString(),
                        anyString(),
                        anyString(),
                        any(),
                        any()))
                .thenAnswer(
                        call ->
                                new CurationActionJpaRepository.Reservation(
                                        new CurationActionJpaRepository.Action(
                                                actionId, call.getArgument(9), "VALIDATING"),
                                        true));
        when(client.curate(any()))
                .thenReturn(
                        new Envelope(
                                200,
                                "ok",
                                mapper.readTree(
                                        "{\"actionId\":\""
                                                + actionId
                                                + "\",\"status\":\"UNKNOWN\"}")));

        assertThatThrownBy(
                        () ->
                                service.apply(
                                        userId,
                                        projectId,
                                        correlationId,
                                        "curation-invalid",
                                        new CurationActionRequest(
                                                CurationActionRequest.ActionType
                                                        .WITHDRAW_ACCEPTED_ASSERTION,
                                                UUID.randomUUID(),
                                                null,
                                                "unsupported")))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode())
                                        .isEqualTo(ErrorCode.AI_SERVICE_UNAVAILABLE));
        verify(repository)
                .finish(actionId, "FAILED_APPLICATION", Instant.parse("2026-11-27T00:00:00Z"));
    }

    private CurationActionJpaRepository.RequestRecord requestRecord(
            UUID requestId,
            UUID requestBuildId,
            String approvalStatus,
            String applicationStatus,
            UUID reviewerMemberId,
            Instant reviewedAt,
            String reviewReason) {
        return new CurationActionJpaRepository.RequestRecord(
                requestId,
                projectId,
                requestBuildId,
                UUID.randomUUID(),
                "Project Curator",
                "curator@example.test",
                "DELETE_EXISTING_ENTITY",
                UUID.randomUUID(),
                null,
                "Duplicate entity",
                "{}",
                approvalStatus,
                applicationStatus,
                Instant.parse("2026-11-27T00:00:00Z"),
                reviewerMemberId,
                reviewerMemberId == null ? null : "Project Owner",
                reviewedAt,
                reviewReason);
    }
}
