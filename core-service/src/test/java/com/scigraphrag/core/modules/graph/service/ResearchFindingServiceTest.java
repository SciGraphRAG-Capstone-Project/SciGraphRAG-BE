package com.scigraphrag.core.modules.graph.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.common.api.ApiResponse;
import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.integration.ai.client.AiGraphClient;
import com.scigraphrag.core.integration.ai.dto.AiGraphDtos.Envelope;
import com.scigraphrag.core.modules.authorization.enums.ProjectPermissionCode;
import com.scigraphrag.core.modules.graph.dto.request.SaveResearchFindingRequest;
import com.scigraphrag.core.modules.graph.service.impl.ResearchFindingJpaRepository;
import com.scigraphrag.core.modules.graph.service.impl.ResearchResultJpaRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(MockitoExtension.class)
class ResearchFindingServiceTest {
    @Mock private GraphAccessService access;
    @Mock private ResearchResultJpaRepository results;
    @Mock private ResearchFindingJpaRepository findings;
    @Mock private AiGraphClient client;
    private ResearchFindingService service;

    private final UUID userId = UUID.randomUUID();
    private final UUID projectId = UUID.randomUUID();
    private final UUID memberId = UUID.randomUUID();
    private final UUID buildId = UUID.randomUUID();
    private final UUID resultId = UUID.randomUUID();
    private final UUID findingId = UUID.randomUUID();
    private final UUID correlationId = UUID.randomUUID();
    private final Instant now = Instant.parse("2026-11-27T00:00:00Z");

    @BeforeEach
    void setUp() {
        service =
                new ResearchFindingService(
                        access,
                        results,
                        findings,
                        client,
                        new ObjectMapper(),
                        Clock.fixed(now, ZoneOffset.UTC));
    }

    @Test
    void savesImmutableSnapshotFromAuthoritativeCompletedResult() throws Exception {
        when(access.require(userId, projectId, ProjectPermissionCode.FINDING_MANAGE, true))
                .thenReturn(new GraphAccessService.Access(userId, projectId, memberId, buildId));
        when(results.completed(projectId, resultId, "SCIENTIFIC_QA")).thenReturn(completedResult());
        when(findings.save(
                        any(),
                        any(),
                        any(),
                        any(),
                        any(),
                        anyString(),
                        anyString(),
                        anyString(),
                        anyString(),
                        anyString(),
                        anyString(),
                        anyString(),
                        any(),
                        any()))
                .thenAnswer(
                        call -> storedFinding(call.getArgument(11), "STILL_SUPPORTED", now, null));

        var finding =
                service.save(
                        userId,
                        projectId,
                        correlationId,
                        "finding-key-001",
                        new SaveResearchFindingRequest(
                                SaveResearchFindingRequest.ResultType.SCIENTIFIC_QA,
                                resultId,
                                "A saved answer",
                                null));

        assertThat(finding.findingId()).isEqualTo(findingId);
        assertThat(finding.snapshot())
                .isInstanceOfSatisfying(
                        Map.class,
                        snapshot ->
                                assertThat(snapshot.get("outcome"))
                                        .isEqualTo("INSUFFICIENT_EVIDENCE"));

        var publicMapper = JsonMapper.builder().build();
        var publicJson =
                publicMapper.readTree(
                        publicMapper.writeValueAsBytes(
                                ApiResponse.of(201, "Research Finding saved", finding)));
        assertThat(publicJson.path("data").path("snapshot").path("outcome").stringValue())
                .isEqualTo("INSUFFICIENT_EVIDENCE");
        assertThat(publicJson.path("data").path("snapshot").has("containerNode")).isFalse();
    }

    @Test
    void providerFailureReturnsFindingWithTruthfulUnableToVerifyState() {
        when(access.require(userId, projectId, ProjectPermissionCode.FINDING_VIEW, false))
                .thenReturn(new GraphAccessService.Access(userId, projectId, memberId, buildId));
        when(findings.get(projectId, findingId))
                .thenReturn(
                        storedFinding("a".repeat(64), "STILL_SUPPORTED", now, null),
                        storedFinding(
                                "a".repeat(64),
                                "UNABLE_TO_VERIFY",
                                now,
                                "CURRENT_VALIDITY_UNAVAILABLE"));
        when(client.validateFinding(any())).thenThrow(new IllegalStateException("provider down"));

        var finding = service.get(userId, projectId, correlationId, findingId);

        assertThat(finding.currentValidity()).isEqualTo("UNABLE_TO_VERIFY");
        verify(findings)
                .updateValidity(
                        projectId,
                        findingId,
                        "UNABLE_TO_VERIFY",
                        now,
                        "CURRENT_VALIDITY_UNAVAILABLE");
    }

    @Test
    void rejectsSaveWhenAuthoritativeResultDoesNotBelongToActiveBuild() {
        when(access.require(userId, projectId, ProjectPermissionCode.FINDING_MANAGE, true))
                .thenReturn(new GraphAccessService.Access(userId, projectId, memberId, buildId));
        when(results.completed(projectId, resultId, "HIDDEN_PATH")).thenReturn(null);

        assertThatThrownBy(
                        () ->
                                service.save(
                                        userId,
                                        projectId,
                                        correlationId,
                                        "finding-key-missing",
                                        new SaveResearchFindingRequest(
                                                SaveResearchFindingRequest.ResultType.HIDDEN_PATH,
                                                resultId,
                                                null,
                                                1)))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode())
                                        .isEqualTo(ErrorCode.RESOURCE_NOT_FOUND));
    }

    @Test
    void savesOnlyTheSelectedHiddenConnectionPath() throws Exception {
        when(access.require(userId, projectId, ProjectPermissionCode.FINDING_MANAGE, true))
                .thenReturn(new GraphAccessService.Access(userId, projectId, memberId, buildId));
        when(results.completed(projectId, resultId, "HIDDEN_PATH"))
                .thenReturn(completedHiddenPathResult());
        var savedSnapshot = new AtomicReference<String>();
        var savedSelection = new AtomicReference<String>();
        when(findings.save(
                        any(),
                        any(),
                        any(),
                        any(),
                        any(),
                        anyString(),
                        any(),
                        anyString(),
                        anyString(),
                        anyString(),
                        anyString(),
                        anyString(),
                        any(),
                        any()))
                .thenAnswer(
                        call -> {
                            savedSnapshot.set(call.getArgument(7));
                            savedSelection.set(call.getArgument(9));
                            return storedFinding(
                                    call.getArgument(11), "STILL_SUPPORTED", now, null);
                        });

        service.save(
                userId,
                projectId,
                correlationId,
                "finding-path-002",
                new SaveResearchFindingRequest(
                        SaveResearchFindingRequest.ResultType.HIDDEN_PATH,
                        resultId,
                        "Selected path",
                        2));

        var snapshot = new ObjectMapper().readTree(savedSnapshot.get());
        assertThat(savedSelection.get()).isEqualTo("PATH_RANK:2");
        assertThat(snapshot.path("selectedPathRank").asInt()).isEqualTo(2);
        assertThat(snapshot.path("paths")).hasSize(1);
        assertThat(snapshot.path("paths").get(0).path("rank").asInt()).isEqualTo(2);
    }

    @Test
    void listsProjectScopedFindingPage() {
        when(access.require(userId, projectId, ProjectPermissionCode.FINDING_VIEW, false))
                .thenReturn(new GraphAccessService.Access(userId, projectId, memberId, buildId));
        when(findings.count(projectId)).thenReturn(1L);
        when(findings.list(projectId, 0, 20))
                .thenReturn(List.of(storedFinding("a".repeat(64), "STILL_SUPPORTED", now, null)));

        var page = service.list(userId, projectId, 0, 20);

        assertThat(page.items()).hasSize(1);
        assertThat(page.page().first()).isTrue();
        assertThat(page.page().last()).isTrue();
    }

    @Test
    void refreshesFindingWithCompatibleProviderValidity() throws Exception {
        when(access.require(userId, projectId, ProjectPermissionCode.FINDING_VIEW, false))
                .thenReturn(new GraphAccessService.Access(userId, projectId, memberId, buildId));
        when(findings.get(projectId, findingId))
                .thenReturn(
                        storedFinding("a".repeat(64), "STILL_SUPPORTED", now, null),
                        storedFinding(
                                "a".repeat(64), "NO_LONGER_SUPPORTED", now.plusSeconds(60), null));
        when(client.validateFinding(any()))
                .thenReturn(
                        new Envelope(
                                200,
                                "ok",
                                new ObjectMapper()
                                        .readTree(
                                                "{\"findingId\":\""
                                                        + findingId
                                                        + "\",\"currentValidity\":"
                                                        + "\"NO_LONGER_SUPPORTED\","
                                                        + "\"checkedAt\":\"2026-11-27T00:01:00Z\"}")));

        var finding = service.get(userId, projectId, correlationId, findingId);

        assertThat(finding.currentValidity()).isEqualTo("NO_LONGER_SUPPORTED");
        verify(findings)
                .updateValidity(
                        projectId, findingId, "NO_LONGER_SUPPORTED", now.plusSeconds(60), null);
    }

    private ResearchResultJpaRepository.Snapshot completedResult() {
        return new ResearchResultJpaRepository.Snapshot(
                resultId,
                projectId,
                buildId,
                memberId,
                "SCIENTIFIC_QA",
                "qa-key",
                "a".repeat(64),
                "COMPLETED",
                "{\"resultId\":\""
                        + resultId
                        + "\",\"buildId\":\""
                        + buildId
                        + "\",\"outcome\":\"INSUFFICIENT_EVIDENCE\",\"citations\":[]}",
                "b".repeat(64),
                null,
                now);
    }

    private ResearchResultJpaRepository.Snapshot completedHiddenPathResult() {
        return new ResearchResultJpaRepository.Snapshot(
                resultId,
                projectId,
                buildId,
                memberId,
                "HIDDEN_PATH",
                "hidden-key",
                "c".repeat(64),
                "COMPLETED",
                "{\"resultId\":\""
                        + resultId
                        + "\",\"buildId\":\""
                        + buildId
                        + "\",\"paths\":[{\"rank\":1,\"score\":0.91,\"hops\":[]},"
                        + "{\"rank\":2,\"score\":0.84,\"hops\":[]}]}",
                "d".repeat(64),
                null,
                now);
    }

    private ResearchFindingJpaRepository.Finding storedFinding(
            String requestHash, String validity, Instant checkedAt, String error) {
        return new ResearchFindingJpaRepository.Finding(
                findingId,
                projectId,
                buildId,
                memberId,
                resultId,
                "SCIENTIFIC_QA",
                "A saved answer",
                completedResult().payload(),
                completedResult().payloadHash(),
                validity,
                requestHash,
                now,
                checkedAt,
                error,
                "Researcher",
                "researcher@example.test");
    }
}
