package com.scigraphrag.core.modules.graph.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.config.graph.GraphPipelineProperties;
import com.scigraphrag.core.modules.graph.dto.request.CreateGraphBuildRequest;
import com.scigraphrag.core.modules.graph.service.impl.GraphBuildCandidateJpaRepository;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class CreateGraphBuildServiceTest {
    private final UUID actorId = UUID.randomUUID();
    private final UUID projectId = UUID.randomUUID();
    private final UUID paperId = UUID.randomUUID();
    private GraphBuildInputService inputs;
    private GraphBuildCandidateJpaRepository repository;
    private GraphBuildManifestService manifests;
    private CreateGraphBuildService service;

    @BeforeEach
    void setUp() {
        inputs = mock(GraphBuildInputService.class);
        repository = mock(GraphBuildCandidateJpaRepository.class);
        manifests = mock(GraphBuildManifestService.class);
        service =
                new CreateGraphBuildService(
                        inputs,
                        manifests,
                        mock(GraphBuildCandidateService.class),
                        repository,
                        mock(GraphBuildQueryService.class),
                        pipeline("research-v1"));
    }

    @Test
    void rejectsMissingAndDuplicateSelectionsBeforeAccessingProject() {
        for (CreateGraphBuildRequest request :
                List.of(
                        new CreateGraphBuildRequest(null, "BUILD", null),
                        new CreateGraphBuildRequest(List.of(paperId, paperId), "BUILD", null))) {
            assertThatThrownBy(() -> service.create(actorId, projectId, "key", request))
                    .isInstanceOfSatisfying(
                            ApiException.class,
                            error ->
                                    assertThat(error.errorCode())
                                            .isEqualTo(ErrorCode.VALIDATION_ERROR));
        }
        assertThatThrownBy(() -> service.create(actorId, projectId, "key", null))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(inputs, repository, manifests);
    }

    @Test
    void artifactReuseRequiresRebuildMode() {
        assertThatThrownBy(
                        () ->
                                service.create(
                                        actorId,
                                        projectId,
                                        "request-1",
                                        new CreateGraphBuildRequest(
                                                List.of(paperId),
                                                "BUILD",
                                                null,
                                                UUID.randomUUID())))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode())
                                        .isEqualTo(ErrorCode.VALIDATION_ERROR));
        verifyNoInteractions(inputs, repository, manifests);
    }

    @Test
    void rejectsUnapprovedPipelineBeforeAccessingProject() {
        assertThatThrownBy(
                        () ->
                                service.create(
                                        actorId,
                                        projectId,
                                        "key",
                                        new CreateGraphBuildRequest(
                                                List.of(paperId), "BUILD", "unapproved")))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode()).isEqualTo(ErrorCode.BUILD_NOT_READY));
        verifyNoInteractions(inputs, repository, manifests);
    }

    @Test
    void rejectsProjectWithoutPublishedOntologyRelease() {
        when(inputs.authorize(actorId, projectId))
                .thenReturn(
                        mock(
                                com.scigraphrag.core.modules.project.service.ProjectService
                                        .ProjectView.class));
        assertThatThrownBy(
                        () ->
                                service.create(
                                        actorId,
                                        projectId,
                                        "key",
                                        new CreateGraphBuildRequest(
                                                List.of(paperId), "BUILD", null)))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode()).isEqualTo(ErrorCode.DOMAIN_INACTIVE));
        verify(repository).publishedRelease(projectId);
        verifyNoInteractions(manifests);
    }

    @Test
    void rejectsPublishedReleaseWithoutOntologySnapshot() {
        when(inputs.authorize(actorId, projectId))
                .thenReturn(
                        mock(
                                com.scigraphrag.core.modules.project.service.ProjectService
                                        .ProjectView.class));
        UUID releaseId = UUID.randomUUID();
        when(repository.publishedRelease(projectId)).thenReturn(releaseId);
        assertThatThrownBy(
                        () ->
                                service.create(
                                        actorId,
                                        projectId,
                                        "key",
                                        new CreateGraphBuildRequest(
                                                List.of(paperId), "BUILD", null)))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode()).isEqualTo(ErrorCode.BUILD_NOT_READY));
        verify(repository).ontologySnapshot(projectId, releaseId);
        verifyNoInteractions(manifests);
    }

    private static GraphPipelineProperties pipeline(String configId) {
        return new GraphPipelineProperties(
                configId,
                "llm-api",
                "model",
                "v1",
                "low",
                2048,
                "embedding-api",
                "model",
                "v1",
                768,
                true,
                "cosine",
                "cls",
                512);
    }
}
