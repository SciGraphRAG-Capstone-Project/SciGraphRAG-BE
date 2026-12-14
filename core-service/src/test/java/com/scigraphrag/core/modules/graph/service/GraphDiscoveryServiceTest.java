package com.scigraphrag.core.modules.graph.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.integration.ai.client.AiGraphClient;
import com.scigraphrag.core.integration.ai.dto.AiGraphDtos.Envelope;
import com.scigraphrag.core.modules.authorization.enums.ProjectPermissionCode;
import com.scigraphrag.core.modules.graph.dto.request.GraphQueryRequest;
import com.scigraphrag.core.modules.paper.service.PaperLibraryService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class GraphDiscoveryServiceTest {
    @Mock private GraphAccessService access;
    @Mock private AiGraphClient client;
    @Mock private PaperLibraryService papers;
    private final ObjectMapper mapper = new ObjectMapper();
    private GraphDiscoveryService service;

    private final UUID userId = UUID.randomUUID();
    private final UUID projectId = UUID.randomUUID();
    private final UUID memberId = UUID.randomUUID();
    private final UUID buildId = UUID.randomUUID();
    private final UUID correlationId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new GraphDiscoveryService(access, client, papers);
    }

    @Test
    void queryFixesAuthorizedActiveBuildAndReturnsCompatibleData() throws Exception {
        when(access.requireReadBuild(userId, projectId, ProjectPermissionCode.GRAPH_VIEW, null))
                .thenReturn(
                        new GraphAccessService.ReadAccess(
                                new GraphAccessService.Access(userId, projectId, memberId, buildId),
                                true,
                                1));
        when(client.query(any()))
                .thenReturn(
                        new Envelope(
                                200,
                                "ok",
                                mapper.readTree(
                                        "{\"buildId\":\""
                                                + buildId
                                                + "\",\"nodes\":[],\"edges\":[],\"truncated\":false}")));

        var result =
                service.query(
                        userId,
                        projectId,
                        correlationId,
                        new GraphQueryRequest(
                                GraphQueryRequest.QueryType.SEARCH,
                                "aspirin",
                                List.of(),
                                List.of(),
                                List.of(),
                                null,
                                null));

        assertThat(result.path("buildId").asText()).isEqualTo(buildId.toString());
        verify(client).query(any());
    }

    @Test
    void rejectsProviderDataForAnotherBuild() throws Exception {
        when(access.requireReadBuild(userId, projectId, ProjectPermissionCode.GRAPH_VIEW, null))
                .thenReturn(
                        new GraphAccessService.ReadAccess(
                                new GraphAccessService.Access(userId, projectId, memberId, buildId),
                                true,
                                1));
        when(client.query(any()))
                .thenReturn(
                        new Envelope(
                                200,
                                "ok",
                                mapper.readTree(
                                        "{\"buildId\":\""
                                                + UUID.randomUUID()
                                                + "\",\"nodes\":[],\"edges\":[],\"truncated\":false}")));

        assertThatThrownBy(
                        () ->
                                service.query(
                                        userId,
                                        projectId,
                                        correlationId,
                                        new GraphQueryRequest(
                                                GraphQueryRequest.QueryType.SEARCH,
                                                "x",
                                                List.of(),
                                                List.of(),
                                                List.of(),
                                                2,
                                                10)))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode())
                                        .isEqualTo(ErrorCode.AI_SERVICE_UNAVAILABLE));
    }

    @Test
    void rejectsDuplicateFiltersBeforeProviderCall() {
        when(access.requireReadBuild(userId, projectId, ProjectPermissionCode.GRAPH_VIEW, null))
                .thenReturn(
                        new GraphAccessService.ReadAccess(
                                new GraphAccessService.Access(userId, projectId, memberId, buildId),
                                true,
                                1));

        assertThatThrownBy(
                        () ->
                                service.query(
                                        userId,
                                        projectId,
                                        correlationId,
                                        new GraphQueryRequest(
                                                GraphQueryRequest.QueryType.SEARCH,
                                                "aspirin",
                                                List.of(),
                                                List.of("DRUG", "DRUG"),
                                                List.of(),
                                                2,
                                                100)))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode())
                                        .isEqualTo(ErrorCode.VALIDATION_ERROR));
        verify(client, never()).query(any());
    }

    @Test
    void historicalBuildAllowsOnlyReadOnlyOverview() throws Exception {
        when(access.requireReadBuild(userId, projectId, ProjectPermissionCode.GRAPH_VIEW, buildId))
                .thenReturn(
                        new GraphAccessService.ReadAccess(
                                new GraphAccessService.Access(userId, projectId, memberId, buildId),
                                false,
                                3));
        when(client.query(any()))
                .thenReturn(
                        new Envelope(
                                200,
                                "ok",
                                mapper.readTree(
                                        "{\"buildId\":\""
                                                + buildId
                                                + "\",\"nodes\":[],\"edges\":[],\"truncated\":false}")));

        var result =
                service.query(
                        userId,
                        projectId,
                        correlationId,
                        buildId,
                        new GraphQueryRequest(
                                GraphQueryRequest.QueryType.SEARCH,
                                null,
                                List.of(),
                                List.of(),
                                List.of(),
                                1,
                                500,
                                500));

        assertThat(result.path("readOnly").asBoolean()).isTrue();
        assertThat(result.path("buildNumber").asInt()).isEqualTo(3);
        verify(client).query(argThat(request -> Integer.valueOf(500).equals(request.offset())));
    }

    @Test
    void historicalBuildRejectsSearchBeforeProviderCall() {
        when(access.requireReadBuild(userId, projectId, ProjectPermissionCode.GRAPH_VIEW, buildId))
                .thenReturn(
                        new GraphAccessService.ReadAccess(
                                new GraphAccessService.Access(userId, projectId, memberId, buildId),
                                false,
                                3));

        assertThatThrownBy(
                        () ->
                                service.query(
                                        userId,
                                        projectId,
                                        correlationId,
                                        buildId,
                                        new GraphQueryRequest(
                                                GraphQueryRequest.QueryType.SEARCH,
                                                "aspirin",
                                                List.of(),
                                                List.of(),
                                                List.of(),
                                                1,
                                                100)))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode())
                                        .isEqualTo(ErrorCode.BUILD_VERSION_CONFLICT));
        verify(client, never()).query(any());
    }

    @Test
    void evidenceRejectsProviderTargetTypeMismatch() throws Exception {
        UUID targetId = UUID.randomUUID();
        when(access.requireReadBuild(
                        userId, projectId, ProjectPermissionCode.GRAPH_EVIDENCE_VIEW, null))
                .thenReturn(
                        new GraphAccessService.ReadAccess(
                                new GraphAccessService.Access(userId, projectId, memberId, buildId),
                                true,
                                1));
        when(client.evidence(any()))
                .thenReturn(
                        new Envelope(
                                200,
                                "ok",
                                mapper.readTree(
                                        "{\"buildId\":\""
                                                + buildId
                                                + "\",\"targetType\":\"RELATION\",\"targetId\":\""
                                                + targetId
                                                + "\",\"evidence\":[],\"assertions\":[]}")));

        assertThatThrownBy(
                        () ->
                                service.evidence(
                                        userId, projectId, correlationId, "ENTITY", targetId))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode())
                                        .isEqualTo(ErrorCode.AI_SERVICE_UNAVAILABLE));
    }

    @Test
    void evidenceEnrichesNestedPaperReferencesOnceAndPreservesExistingTitles() throws Exception {
        UUID targetId = UUID.randomUUID();
        UUID paperId = UUID.randomUUID();
        when(access.requireReadBuild(
                        userId, projectId, ProjectPermissionCode.GRAPH_EVIDENCE_VIEW, null))
                .thenReturn(
                        new GraphAccessService.ReadAccess(
                                new GraphAccessService.Access(userId, projectId, memberId, buildId),
                                true,
                                1));
        var paper = mock(PaperLibraryService.Paper.class);
        when(paper.title()).thenReturn("Verified paper");
        when(papers.get(userId, projectId, paperId)).thenReturn(paper);
        when(client.evidence(any()))
                .thenReturn(
                        new Envelope(
                                200,
                                "ok",
                                mapper.readTree(
                                        "{\"buildId\":\""
                                                + buildId
                                                + "\",\"targetType\":\"ENTITY\",\"targetId\":\""
                                                + targetId
                                                + "\",\"evidence\":[{\"paperId\":\""
                                                + paperId
                                                + "\"},{\"nested\":{\"paperId\":\""
                                                + paperId
                                                + "\"}},{\"paperId\":\"not-a-uuid\"}],\"assertions\":[{\"paperId\":\""
                                                + paperId
                                                + "\",\"paperTitle\":\"Provider title\"}]}")));

        var result = service.evidence(userId, projectId, correlationId, "ENTITY", targetId);

        assertThat(result.path("evidence").get(0).path("paperTitle").asText())
                .isEqualTo("Verified paper");
        assertThat(result.path("evidence").get(1).path("nested").path("paperTitle").asText())
                .isEqualTo("Verified paper");
        assertThat(result.path("assertions").get(0).path("paperTitle").asText())
                .isEqualTo("Provider title");
        verify(papers).get(userId, projectId, paperId);
    }

    @Test
    void assertionsReturnsCompatiblePage() throws Exception {
        when(access.require(userId, projectId, ProjectPermissionCode.GRAPH_REVIEW, false))
                .thenReturn(new GraphAccessService.Access(userId, projectId, memberId, buildId));
        when(client.assertions(any()))
                .thenReturn(
                        new Envelope(
                                200,
                                "ok",
                                mapper.readTree(
                                        "{\"items\":[],\"page\":{\"page\":0,\"size\":20,"
                                                + "\"totalElements\":0,\"totalPages\":0,"
                                                + "\"first\":true,\"last\":true}}")));

        var result =
                service.assertions(userId, projectId, correlationId, "ACCEPTED", "aspirin", 0, 20);

        assertThat(result.path("items").isArray()).isTrue();
        assertThat(result.path("page").isObject()).isTrue();
    }

    @Test
    void rejectsMissingProviderEnvelopeData() {
        when(access.require(userId, projectId, ProjectPermissionCode.GRAPH_REVIEW, false))
                .thenReturn(new GraphAccessService.Access(userId, projectId, memberId, buildId));
        when(client.assertions(any())).thenReturn(new Envelope(200, "ok", null));

        assertThatThrownBy(
                        () ->
                                service.assertions(
                                        userId, projectId, correlationId, null, null, 0, 20))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode())
                                        .isEqualTo(ErrorCode.AI_SERVICE_UNAVAILABLE));
    }
}
