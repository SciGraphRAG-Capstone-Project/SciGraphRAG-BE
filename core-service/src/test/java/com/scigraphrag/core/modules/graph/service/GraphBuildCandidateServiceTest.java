package com.scigraphrag.core.modules.graph.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.graph.service.impl.GraphBuildCandidateJpaRepository;
import com.scigraphrag.core.modules.project.enums.MemberStatus;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import com.scigraphrag.core.modules.project.enums.ProjectStatus;
import com.scigraphrag.core.modules.project.service.ProjectService;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class GraphBuildCandidateServiceTest {
    private final GraphBuildCandidateJpaRepository repository =
            mock(GraphBuildCandidateJpaRepository.class);
    private final GraphBuildInputService inputs = mock(GraphBuildInputService.class);
    private final GraphBuildCandidateService service =
            new GraphBuildCandidateService(
                    repository, inputs, new ObjectMapper(), Clock.systemUTC());
    private final UUID actor = UUID.randomUUID();
    private final UUID project = UUID.randomUUID();
    private final UUID paper = UUID.randomUUID();
    private final UUID member = UUID.randomUUID();
    private final UUID release = UUID.randomUUID();
    private final UUID build = UUID.randomUUID();
    private final UUID job = UUID.randomUUID();
    private final UUID correlation = UUID.randomUUID();
    private final List<GraphBuildInputService.SourceInput> selected =
            List.of(
                    new GraphBuildInputService.SourceInput(
                            UUID.randomUUID(),
                            paper,
                            UUID.randomUUID(),
                            UUID.randomUUID(),
                            "source.pdf",
                            "a".repeat(64),
                            new GraphProcessingInputRepository.ProcessingInput(
                                    UUID.randomUUID(),
                                    "parse-v1",
                                    "parse.json",
                                    "b".repeat(64),
                                    "chunks.json",
                                    "c".repeat(64))));
    private final GraphBuildManifestService.Manifest manifest =
            new GraphBuildManifestService.Manifest(
                    "projects/" + project + "/builds/" + build + "/input-manifest.json",
                    "d".repeat(64),
                    1024);

    @BeforeEach
    void setup() {
        var membership =
                new ProjectService.MembershipView(
                        member,
                        project,
                        actor,
                        ProjectRole.OWNER,
                        MemberStatus.ACTIVE,
                        List.of("GRAPH_BUILD_INITIATE"),
                        null,
                        null);
        when(inputs.authorize(actor, project))
                .thenReturn(
                        new ProjectService.ProjectView(
                                project,
                                "Project",
                                null,
                                ProjectStatus.ACTIVE,
                                UUID.randomUUID(),
                                membership,
                                null,
                                null,
                                null,
                                null));
        when(repository.lockProject(project)).thenReturn(true);
        when(repository.releaseMatches(project, release)).thenReturn(true);
        when(repository.nextNumber(project)).thenReturn(1);
        when(inputs.prepare(actor, project, List.of(paper))).thenReturn(selected);
    }

    @Test
    void candidateJobAuditAndCommandAreCommittedTogether() throws Exception {
        assertThat(commit()).isEqualTo(new GraphBuildCandidateService.Candidate(build, job, true));
        verify(repository)
                .insertJob(
                        eq(job),
                        eq(project),
                        eq(member),
                        eq("BUILD"),
                        eq(correlation),
                        eq("request-1"),
                        matches("[0-9a-f]{64}"),
                        any());
        verify(repository)
                .insertBuild(
                        eq(build),
                        eq(project),
                        eq(job),
                        eq(1),
                        eq("BUILD"),
                        contains(paper.toString()),
                        eq(manifest.objectKey()),
                        eq(manifest.sha256()),
                        eq(release),
                        eq("pipeline-v1"),
                        any());
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        verify(repository)
                .appendOutbox(any(), eq(build), eq("BUILD_GRAPH"), payload.capture(), any());
        var envelope = new ObjectMapper().readTree(payload.getValue());
        assertThat(envelope.required("data").required("manifestHash").asText())
                .isEqualTo(manifest.sha256());
        assertThat(envelope.required("aggregateId").asText()).isEqualTo(build.toString());
        verify(repository)
                .audit(eq(project), eq(actor), eq(member), eq(build), eq(correlation), any());
    }

    @Test
    void rebuildCommandCarriesCompletedSourceArtifactReference() throws Exception {
        UUID sourceBuildId = UUID.randomUUID();
        assertThat(
                        service.commit(
                                actor,
                                project,
                                "rebuild-request-1",
                                List.of(paper),
                                "REBUILD",
                                "pipeline-v1",
                                release,
                                build,
                                job,
                                correlation,
                                selected,
                                manifest,
                                sourceBuildId))
                .isEqualTo(new GraphBuildCandidateService.Candidate(build, job, true));
        ArgumentCaptor<String> payload = ArgumentCaptor.forClass(String.class);
        verify(repository)
                .appendOutbox(any(), eq(build), eq("REBUILD_GRAPH"), payload.capture(), any());
        var envelope = new ObjectMapper().readTree(payload.getValue());
        assertThat(envelope.required("data").required("reuseArtifactFromBuildId").asText())
                .isEqualTo(sourceBuildId.toString());
    }

    @Test
    void retryWithSameKeyReturnsExistingBuildWithoutNewEffect() {
        commit();
        ArgumentCaptor<String> requestHash = ArgumentCaptor.forClass(String.class);
        verify(repository)
                .insertJob(any(), any(), any(), any(), any(), any(), requestHash.capture(), any());
        when(repository.prior(project, "request-1"))
                .thenReturn(
                        new GraphBuildCandidateJpaRepository.Prior(
                                requestHash.getValue(), build, job));
        assertThat(commit()).isEqualTo(new GraphBuildCandidateService.Candidate(build, job, false));
        verify(repository, times(1)).appendOutbox(any(), any(), any(), any(), any());
    }

    @Test
    void conflictingCandidateCannotPublishCommand() {
        when(repository.hasCandidate(project)).thenReturn(true);
        assertThatThrownBy(this::commit).isInstanceOf(ApiException.class);
        verify(repository, never()).appendOutbox(any(), any(), any(), any(), any());
    }

    @Test
    void staleSelectedSourceCannotPublishCommand() {
        when(inputs.prepare(actor, project, List.of(paper))).thenReturn(List.of());
        assertThatThrownBy(this::commit).isInstanceOf(ApiException.class);
        verify(repository, never()).appendOutbox(any(), any(), any(), any(), any());
    }

    @Test
    void idempotencyKeyWithDifferentRequestCannotPublishAgain() {
        when(repository.prior(project, "request-1"))
                .thenReturn(new GraphBuildCandidateJpaRepository.Prior("f".repeat(64), build, job));
        assertThatThrownBy(this::commit).isInstanceOf(ApiException.class);
        verify(repository, never()).appendOutbox(any(), any(), any(), any(), any());
    }

    @Test
    void ontologyReleaseOutsideApprovedProjectCannotPublish() {
        when(repository.releaseMatches(project, release)).thenReturn(false);
        assertThatThrownBy(this::commit).isInstanceOf(ApiException.class);
        verify(repository, never()).appendOutbox(any(), any(), any(), any(), any());
    }

    @Test
    void invalidManifestCannotPublish() {
        var bad =
                new GraphBuildManifestService.Manifest(
                        "other-project/manifest.json", "d".repeat(64), 12);
        assertThatThrownBy(
                        () ->
                                service.commit(
                                        actor,
                                        project,
                                        "request-1",
                                        List.of(paper),
                                        "BUILD",
                                        "pipeline-v1",
                                        release,
                                        build,
                                        job,
                                        correlation,
                                        selected,
                                        bad))
                .isInstanceOf(ApiException.class);
        verify(repository, never()).appendOutbox(any(), any(), any(), any(), any());
    }

    @Test
    void invalidRequestFieldsDoNotAcquireProjectLock() {
        rejectsBeforeLock(
                null, project, "request-1", List.of(paper), "BUILD", "pipeline-v1", release);
        rejectsBeforeLock(
                actor, null, "request-1", List.of(paper), "BUILD", "pipeline-v1", release);
        rejectsBeforeLock(actor, project, null, List.of(paper), "BUILD", "pipeline-v1", release);
        rejectsBeforeLock(actor, project, " ", List.of(paper), "BUILD", "pipeline-v1", release);
        rejectsBeforeLock(
                actor, project, "x".repeat(201), List.of(paper), "BUILD", "pipeline-v1", release);
        rejectsBeforeLock(actor, project, "request-1", null, "BUILD", "pipeline-v1", release);
        rejectsBeforeLock(actor, project, "request-1", List.of(), "BUILD", "pipeline-v1", release);
        rejectsBeforeLock(
                actor,
                project,
                "request-1",
                java.util.Arrays.asList(paper, null),
                "BUILD",
                "pipeline-v1",
                release);
        rejectsBeforeLock(
                actor,
                project,
                "request-1",
                List.of(paper, paper),
                "BUILD",
                "pipeline-v1",
                release);
        rejectsBeforeLock(
                actor, project, "request-1", List.of(paper), "UNKNOWN", "pipeline-v1", release);
        rejectsBeforeLock(actor, project, "request-1", List.of(paper), "BUILD", null, release);
        rejectsBeforeLock(
                actor, project, "request-1", List.of(paper), "BUILD", "pipeline-v1", null);
        verifyNoInteractions(repository, inputs);
    }

    private void rejectsBeforeLock(
            UUID actorId,
            UUID projectId,
            String key,
            List<UUID> paperIds,
            String mode,
            String configId,
            UUID releaseId) {
        assertThatThrownBy(
                        () ->
                                service.commit(
                                        actorId,
                                        projectId,
                                        key,
                                        paperIds,
                                        mode,
                                        configId,
                                        releaseId,
                                        build,
                                        job,
                                        correlation,
                                        selected,
                                        manifest))
                .isInstanceOf(ApiException.class);
    }

    private GraphBuildCandidateService.Candidate commit() {
        return service.commit(
                actor,
                project,
                "request-1",
                List.of(paper),
                "BUILD",
                "pipeline-v1",
                release,
                build,
                job,
                correlation,
                selected,
                manifest);
    }
}
