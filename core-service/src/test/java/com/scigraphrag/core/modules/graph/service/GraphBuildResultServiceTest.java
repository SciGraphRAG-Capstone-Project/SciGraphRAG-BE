package com.scigraphrag.core.modules.graph.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.common.exception.ApiException;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class GraphBuildResultServiceTest {
    private final EntityManager em = mock(EntityManager.class);
    private final Query query = mock(Query.class);
    private final GraphActivationService activation = mock(GraphActivationService.class);
    private final GraphBuildResultService service =
            new GraphBuildResultService(em, new ObjectMapper(), activation);
    private final UUID projectId = UUID.fromString("10000000-0000-4000-8000-000000000004");
    private final UUID buildId = UUID.fromString("10000000-0000-4000-8000-000000000003");
    private final UUID jobId = UUID.fromString("10000000-0000-4000-8000-000000000005");
    private final String hash = "a".repeat(64);

    @BeforeEach
    void setup() {
        when(em.createNativeQuery(anyString())).thenReturn(query);
        when(query.setParameter(anyString(), any())).thenReturn(query);
        when(query.executeUpdate()).thenReturn(1);
        when(query.getResultList())
                .thenReturn(
                        Collections.singletonList(projectId),
                        Collections.singletonList(new Object[] {"RUNNING", jobId, hash}));
    }

    @Test
    void activationWaitsUntilValidationTransactionCommits() throws Exception {
        TransactionSynchronizationManager.initSynchronization();
        try {
            assertThat(service.accept(fixture("graph-built-v1.json"))).isTrue();
            verifyNoInteractions(activation);

            for (TransactionSynchronization synchronization :
                    TransactionSynchronizationManager.getSynchronizations()) {
                synchronization.afterCommit();
            }

            verify(activation)
                    .applyResult(
                            projectId,
                            buildId,
                            jobId,
                            hash,
                            new GraphActivationService.GateResult(true, true, true, true));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void successfulResultPassesAllGatesToAtomicActivation() throws Exception {
        when(activation.applyResult(eq(projectId), eq(buildId), eq(jobId), eq(hash), any()))
                .thenReturn(true);
        assertThat(service.accept(fixture("graph-built-v1.json"))).isTrue();
        verify(activation)
                .applyResult(
                        projectId,
                        buildId,
                        jobId,
                        hash,
                        new GraphActivationService.GateResult(true, true, true, true));
        verify(em).createNativeQuery(argThat(sql -> sql.contains("quality_summary")));
        verify(em).createNativeQuery(argThat(sql -> sql.contains("UPDATE inbox_events")));
    }

    @Test
    void durableStartedEventMovesQueuedBuildAndJobToRunning() throws Exception {
        when(query.getResultList())
                .thenReturn(Collections.singletonList(new Object[] {"QUEUED", jobId, hash}));

        assertThat(service.started(fixture("graph-build-started-v1.json"))).isTrue();

        verify(em)
                .createNativeQuery(
                        argThat(
                                sql ->
                                        sql.contains("UPDATE graph_builds")
                                                && sql.contains("SET status='RUNNING'")));
        verify(em)
                .createNativeQuery(
                        argThat(
                                sql ->
                                        sql.contains("graph_build_status_history")
                                                && sql.contains("'RUNNING'")));
    }

    @Test
    void startedEventIdentityRejectsAConflictingRedelivery() throws Exception {
        when(query.executeUpdate()).thenReturn(0);
        when(query.getSingleResult()).thenReturn(null, "f".repeat(64));

        assertThatThrownBy(() -> service.started(fixture("graph-build-started-v1.json")))
                .isInstanceOf(ApiException.class);

        verify(em, never()).createNativeQuery(argThat(sql -> sql.contains("UPDATE graph_builds")));
    }

    @Test
    void workerFailureNeverPassesSuccessfulGates() throws Exception {
        when(activation.applyResult(projectId, buildId, jobId, hash, null)).thenReturn(false);
        assertThat(service.accept(fixture("graph-build-failed-v1.json"))).isTrue();
        verify(activation).applyResult(projectId, buildId, jobId, hash, null);
        verify(query).setParameter("code", "ARTIFACT_VALIDATION_FAILED");
    }

    @Test
    void mismatchedManifestRejectsBeforeActivation() throws Exception {
        when(query.getResultList())
                .thenReturn(
                        Collections.singletonList(projectId),
                        Collections.singletonList(new Object[] {"RUNNING", jobId, "b".repeat(64)}));
        assertThatThrownBy(() -> service.accept(fixture("graph-built-v1.json")))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(activation);
    }

    @Test
    void exactRedeliveryDoesNotReapply() throws Exception {
        byte[] body = fixture("graph-built-v1.json");
        when(query.executeUpdate()).thenReturn(0);
        when(query.getSingleResult())
                .thenReturn(
                        java.util.HexFormat.of()
                                .formatHex(MessageDigest.getInstance("SHA-256").digest(body)));
        assertThat(service.accept(body)).isFalse();
        verifyNoInteractions(activation);
    }

    @Test
    void exactResultRedeliveryCompletesBuildLeftInValidating() throws Exception {
        byte[] body = fixture("graph-built-v1.json");
        when(query.executeUpdate()).thenReturn(0);
        when(query.getSingleResult())
                .thenReturn(
                        java.util.HexFormat.of()
                                .formatHex(MessageDigest.getInstance("SHA-256").digest(body)));
        when(query.getResultList())
                .thenReturn(
                        Collections.singletonList(projectId),
                        Collections.singletonList(new Object[] {"VALIDATING", jobId, hash}));

        assertThat(service.accept(body)).isFalse();

        verify(activation)
                .applyResult(
                        projectId,
                        buildId,
                        jobId,
                        hash,
                        new GraphActivationService.GateResult(true, true, true, true));
    }

    @Test
    void resultWithWrongAggregateRejectsBeforeDatabaseAccess() throws Exception {
        byte[] body =
                new String(fixture("graph-built-v1.json"), StandardCharsets.UTF_8)
                        .replace(
                                "\"aggregateId\": \"10000000-0000-4000-8000-000000000003\"",
                                "\"aggregateId\": \"10000000-0000-4000-8000-000000000009\"")
                        .getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> service.accept(body)).isInstanceOf(ApiException.class);
        verifyNoInteractions(em, activation);
    }

    @Test
    void wrongProducerCannotActivate() throws Exception {
        rejectBeforeDatabase("\"producer\": \"ai-worker\"", "\"producer\": \"unknown\"");
    }

    @Test
    void nonBooleanGateCannotActivate() throws Exception {
        rejectBeforeDatabase("\"artifactGatePassed\": true", "\"artifactGatePassed\": \"true\"");
    }

    @Test
    void malformedQualitySummaryCannotActivate() throws Exception {
        rejectBeforeDatabase("\"qualitySummary\": {}", "\"qualitySummary\": []");
    }

    @Test
    void sameMessageIdWithDifferentPayloadCannotReapply() throws Exception {
        when(query.executeUpdate()).thenReturn(0);
        when(query.getSingleResult()).thenReturn("f".repeat(64));
        assertThatThrownBy(() -> service.accept(fixture("graph-built-v1.json")))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(activation);
    }

    @Test
    void rejectsResultWhenProjectNoLongerExists() throws Exception {
        when(query.getResultList()).thenReturn(Collections.emptyList());
        assertThatThrownBy(() -> service.accept(fixture("graph-built-v1.json")))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(activation);
    }

    @Test
    void rejectsResultWhenCandidateIsMissingOrAlreadyFinished() throws Exception {
        when(query.getResultList())
                .thenReturn(Collections.singletonList(projectId), Collections.emptyList());
        assertThatThrownBy(() -> service.accept(fixture("graph-built-v1.json")))
                .isInstanceOf(ApiException.class);
        when(query.getResultList())
                .thenReturn(
                        Collections.singletonList(projectId),
                        Collections.singletonList(new Object[] {"FAILED", jobId, hash}));
        assertThatThrownBy(() -> service.accept(fixture("graph-built-v1.json")))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(activation);
    }

    @Test
    void rejectsCandidateWithDifferentJob() throws Exception {
        when(query.getResultList())
                .thenReturn(
                        Collections.singletonList(projectId),
                        Collections.singletonList(
                                new Object[] {"RUNNING", UUID.randomUUID(), hash}));
        assertThatThrownBy(() -> service.accept(fixture("graph-built-v1.json")))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(activation);
    }

    @Test
    void validatesFailedEventCodeAndManifestHashBeforeDatabaseAccess() throws Exception {
        byte[] failed = fixture("graph-build-failed-v1.json");
        String text = new String(failed, StandardCharsets.UTF_8);
        rejectBodyBeforeDatabase(text.replace("ARTIFACT_VALIDATION_FAILED", "x".repeat(121)));
        rejectBodyBeforeDatabase(text.replace(hash, "not-a-hash"));
    }

    @Test
    void rejectsMalformedStartedEventBeforeDatabaseAccess() throws Exception {
        byte[] started = fixture("graph-build-started-v1.json");
        String text = new String(started, StandardCharsets.UTF_8);
        assertThatThrownBy(
                        () ->
                                service.started(
                                        text.replace("GRAPH_BUILD_STARTED", "GRAPH_BUILT")
                                                .getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(em, activation);
    }

    private void rejectBodyBeforeDatabase(String text) {
        assertThatThrownBy(() -> service.accept(text.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(em, activation);
    }

    private void rejectBeforeDatabase(String oldText, String newText) throws Exception {
        byte[] body =
                new String(fixture("graph-built-v1.json"), StandardCharsets.UTF_8)
                        .replace(oldText, newText)
                        .getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> service.accept(body)).isInstanceOf(ApiException.class);
        verifyNoInteractions(em, activation);
    }

    private byte[] fixture(String name) throws Exception {
        try (var stream = getClass().getResourceAsStream("/contracts/" + name)) {
            return stream.readAllBytes();
        }
    }
}
