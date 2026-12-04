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
import java.util.List;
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
        when(access.require(userId, projectId, ProjectPermissionCode.GRAPH_CURATION_REQUEST, true))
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
        when(access.require(userId, projectId, ProjectPermissionCode.GRAPH_CURATION_REQUEST, true))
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
                        anyString(),
                        anyString(),
                        any(),
                        any()))
                .thenAnswer(
                        call ->
                                new CurationActionJpaRepository.Action(
                                        actionId, call.getArgument(12), "RECORDED"));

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

        assertThat(result)
                .isEqualTo(new CurationService.Result(actionId, "PENDING_OWNER_APPROVAL"));
        verify(client, never()).curate(any());
    }

    @Test
    void researcherSubmissionWaitsForCuratorWithoutCallingGraphProvider() {
        when(access.require(userId, projectId, ProjectPermissionCode.GRAPH_CURATION_REQUEST, true))
                .thenReturn(
                        new GraphAccessService.Access(
                                userId, projectId, memberId, buildId, ProjectRole.RESEARCHER));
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
                        anyString(),
                        anyString(),
                        any(),
                        any()))
                .thenAnswer(
                        call ->
                                new CurationActionJpaRepository.Action(
                                        actionId, call.getArgument(12), "RECORDED"));

        var result =
                service.apply(
                        userId,
                        projectId,
                        correlationId,
                        "researcher-request-001",
                        new CurationActionRequest(
                                CurationActionRequest.ActionType.DELETE_EXISTING_RELATION,
                                UUID.randomUUID(),
                                null,
                                "The relation conflicts with its paper evidence"));

        assertThat(result)
                .isEqualTo(new CurationService.Result(actionId, "PENDING_CURATOR_REVIEW"));
        verify(client, never()).curate(any());
    }

    @Test
    void curatorApprovalForwardsResearcherRequestWithoutApplyingGraphAction() {
        when(access.require(userId, projectId, ProjectPermissionCode.GRAPH_CURATE, true))
                .thenReturn(
                        new GraphAccessService.Access(
                                userId, projectId, memberId, buildId, ProjectRole.CURATOR));
        UUID requestId = UUID.randomUUID();
        var pending = researcherRequestRecord(requestId, "PENDING_CURATOR", null, null);
        var forwarded =
                researcherRequestRecord(
                        requestId,
                        "PENDING_OWNER",
                        memberId,
                        "Evidence supports escalating this correction");
        when(repository.find(projectId, requestId)).thenReturn(pending);
        when(repository.decideAsCurator(
                        any(),
                        any(),
                        any(),
                        anyString(),
                        anyString(),
                        anyString(),
                        anyString(),
                        any()))
                .thenReturn(
                        new CurationActionJpaRepository.DecisionReservation(
                                forwarded, true, false));

        var result =
                service.decide(
                        userId,
                        projectId,
                        requestId,
                        correlationId,
                        "curator-decision-001",
                        new CurationDecisionRequest(
                                CurationDecisionRequest.Decision.APPROVE,
                                "Evidence supports escalating this correction"));

        assertThat(result)
                .isEqualTo(new CurationService.Result(requestId, "PENDING_OWNER_APPROVAL"));
        verify(client, never()).curate(any());
    }

    @Test
    void curatorCanListOnlyRequestsSubmittedByTheirMembership() {
        when(access.require(userId, projectId, ProjectPermissionCode.GRAPH_CURATION_REQUEST, false))
                .thenReturn(
                        new GraphAccessService.Access(
                                userId, projectId, memberId, buildId, ProjectRole.CURATOR));
        UUID requestId = UUID.randomUUID();
        when(repository.listByRequester(projectId, memberId, null, 0, 20))
                .thenReturn(
                        new CurationActionJpaRepository.RequestPage(
                                List.of(
                                        requestRecord(
                                                requestId,
                                                buildId,
                                                "REJECTED",
                                                "RECORDED",
                                                UUID.randomUUID(),
                                                Instant.parse("2026-11-27T00:00:00Z"),
                                                "Keep this entity")),
                                1));

        var result = service.listMine(userId, projectId, "ALL", 0, 20);

        assertThat(result.items()).hasSize(1);
        assertThat(result.items().getFirst().requestId()).isEqualTo(requestId);
        assertThat(result.items().getFirst().reviewReason()).isEqualTo("Keep this entity");
        verify(repository).listByRequester(projectId, memberId, null, 0, 20);
        verify(repository, never()).list(any(), any(), any(Integer.class), any(Integer.class));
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
        when(access.require(userId, projectId, ProjectPermissionCode.GRAPH_CURATION_REQUEST, true))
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
        when(access.require(userId, projectId, ProjectPermissionCode.GRAPH_CURATION_REQUEST, true))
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
        when(access.require(userId, projectId, ProjectPermissionCode.GRAPH_CURATION_REQUEST, true))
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
        when(access.require(userId, projectId, ProjectPermissionCode.GRAPH_CURATION_REQUEST, true))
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

    @Test
    void researcherPendingFilterTargetsCuratorQueue() {
        when(access.require(userId, projectId, ProjectPermissionCode.GRAPH_CURATION_REQUEST, false))
                .thenReturn(
                        new GraphAccessService.Access(
                                userId, projectId, memberId, buildId, ProjectRole.RESEARCHER));
        when(repository.listByRequester(projectId, memberId, "PENDING_CURATOR", 0, 10))
                .thenReturn(new CurationActionJpaRepository.RequestPage(List.of(), 0));

        var page = service.listMine(userId, projectId, "PENDING", 0, 10);

        assertThat(page.items()).isEmpty();
        assertThat(page.page().first()).isTrue();
        assertThat(page.page().last()).isTrue();
        verify(repository).listByRequester(projectId, memberId, "PENDING_CURATOR", 0, 10);
    }

    @Test
    void curatorPendingFilterTargetsOwnerQueue() {
        when(access.require(userId, projectId, ProjectPermissionCode.GRAPH_CURATE, true))
                .thenReturn(
                        new GraphAccessService.Access(
                                userId, projectId, memberId, buildId, ProjectRole.CURATOR));
        when(repository.listForReviewer(projectId, "CURATOR", "PENDING_CURATOR", 1, 10))
                .thenReturn(new CurationActionJpaRepository.RequestPage(List.of(), 11));

        var page = service.list(userId, projectId, "PENDING", 1, 10);

        assertThat(page.page().first()).isFalse();
        assertThat(page.page().last()).isTrue();
        assertThat(page.page().totalPages()).isEqualTo(2);
    }

    @Test
    void rejectsUnsupportedStatusBeforeRepositoryQuery() {
        when(access.require(userId, projectId, ProjectPermissionCode.GRAPH_CURATION_REQUEST, false))
                .thenReturn(
                        new GraphAccessService.Access(
                                userId, projectId, memberId, buildId, ProjectRole.RESEARCHER));
        assertThatThrownBy(() -> service.listMine(userId, projectId, "VALIDATING", 0, 10))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode())
                                        .isEqualTo(ErrorCode.VALIDATION_ERROR));
        verify(repository, never())
                .listByRequester(any(), any(), any(), any(Integer.class), any(Integer.class));
    }

    @Test
    void missingOwnRequestIsNotFound() {
        when(access.require(userId, projectId, ProjectPermissionCode.GRAPH_CURATION_REQUEST, false))
                .thenReturn(
                        new GraphAccessService.Access(
                                userId, projectId, memberId, buildId, ProjectRole.RESEARCHER));
        UUID requestId = UUID.randomUUID();
        assertThatThrownBy(() -> service.getMine(userId, projectId, requestId))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode())
                                        .isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));
        verify(repository).findByRequester(projectId, requestId, memberId);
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
                "CURATOR",
                "DELETE_EXISTING_ENTITY",
                UUID.randomUUID(),
                null,
                "Duplicate entity",
                "{}",
                "PENDING".equals(approvalStatus) ? "PENDING_OWNER" : approvalStatus,
                applicationStatus,
                Instant.parse("2026-11-27T00:00:00Z"),
                null,
                null,
                null,
                null,
                reviewerMemberId,
                reviewerMemberId == null ? null : "Project Owner",
                reviewedAt,
                reviewReason);
    }

    private CurationActionJpaRepository.RequestRecord researcherRequestRecord(
            UUID requestId,
            String approvalStatus,
            UUID curatorReviewerMemberId,
            String curatorReviewReason) {
        return new CurationActionJpaRepository.RequestRecord(
                requestId,
                projectId,
                buildId,
                UUID.randomUUID(),
                "Project Researcher",
                "researcher@example.test",
                "RESEARCHER",
                "DELETE_EXISTING_RELATION",
                UUID.randomUUID(),
                null,
                "The relation conflicts with its paper evidence",
                "{}",
                approvalStatus,
                "RECORDED",
                Instant.parse("2026-11-27T00:00:00Z"),
                curatorReviewerMemberId,
                curatorReviewerMemberId == null ? null : "Project Curator",
                curatorReviewerMemberId == null ? null : Instant.parse("2026-11-27T00:00:00Z"),
                curatorReviewReason,
                null,
                null,
                null,
                null);
    }
}
