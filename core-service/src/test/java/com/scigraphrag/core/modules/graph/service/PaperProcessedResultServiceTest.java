package com.scigraphrag.core.modules.graph.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.common.exception.ApiException;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.Collections;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PaperProcessedResultServiceTest {
    private final EntityManager em = mock(EntityManager.class);
    private final Query query = mock(Query.class);
    private final PaperProcessedResultService service =
            new PaperProcessedResultService(em, new ObjectMapper(), Clock.systemUTC());

    @BeforeEach
    void prepare() {
        when(em.createNativeQuery(anyString())).thenReturn(query);
        when(query.setParameter(anyString(), any())).thenReturn(query);
        when(query.executeUpdate()).thenReturn(1);
        when(query.getResultList())
                .thenReturn(Collections.singletonList(new Object[] {"RUNNING", "a".repeat(64)}));
    }

    @Test
    void matchingRegisteredRunCommitsInboxAndProcessingLineage() throws Exception {
        assertThat(service.accept(fixture())).isTrue();
        verify(em)
                .createNativeQuery(
                        argThat(
                                sql ->
                                        sql.contains("UPDATE paper_processing_runs")
                                                && sql.contains(
                                                        "status IN ('QUEUED', 'RUNNING')")));
        verify(em)
                .createNativeQuery(
                        argThat(
                                sql ->
                                        sql.contains("UPDATE project_papers")
                                                && sql.contains("source_id = :sourceId")));
        verify(em).createNativeQuery(argThat(sql -> sql.contains("UPDATE inbox_events")));
        verify(em).createNativeQuery(argThat(sql -> sql.contains("INSERT INTO audit_events")));
    }

    @Test
    void queuedRunCanCompleteBecauseTheContractHasNoStartedEvent() throws Exception {
        when(query.getResultList())
                .thenReturn(Collections.singletonList(new Object[] {"QUEUED", "a".repeat(64)}));

        assertThat(service.accept(fixture())).isTrue();
        verify(query, times(2)).setParameter("status", "READY");
    }

    @Test
    void missingRegisteredRunCannotBecomeReady() throws Exception {
        when(query.getResultList()).thenReturn(Collections.emptyList());
        assertThatThrownBy(() -> service.accept(fixture())).isInstanceOf(ApiException.class);
        verify(em, never())
                .createNativeQuery(argThat(sql -> sql.contains("UPDATE paper_processing_runs")));
    }

    @Test
    void exactRedeliveryDoesNotReapply() throws Exception {
        byte[] body = fixture();
        when(query.executeUpdate()).thenReturn(0);
        when(query.getSingleResult())
                .thenReturn(
                        java.util.HexFormat.of()
                                .formatHex(MessageDigest.getInstance("SHA-256").digest(body)));
        assertThat(service.accept(body)).isFalse();
        verify(em, never())
                .createNativeQuery(argThat(sql -> sql.contains("UPDATE paper_processing_runs")));
    }

    @Test
    void malformedResultIsRejectedBeforeInboxClaim() {
        assertThatThrownBy(() -> service.accept("{}".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(em);
    }

    @Test
    void wrongMessageTypeIsRejected() throws Exception {
        rejectBeforeClaim("\"PAPER_PROCESSED\"", "\"GRAPH_BUILT\"");
    }

    @Test
    void wrongSchemaVersionIsRejected() throws Exception {
        rejectBeforeClaim("\"schemaVersion\": 1", "\"schemaVersion\": 2");
    }

    @Test
    void wrongProducerIsRejected() throws Exception {
        rejectBeforeClaim("\"producer\": \"ai-worker\"", "\"producer\": \"unknown\"");
    }

    @Test
    void wrongAggregateCannotCompleteRun() throws Exception {
        rejectBeforeClaim(
                "\"aggregateId\": \"40000000-0000-4000-8000-000000000004\"",
                "\"aggregateId\": \"40000000-0000-4000-8000-000000000009\"");
    }

    @Test
    void sourceHashMismatchCannotCompleteRun() throws Exception {
        when(query.getResultList())
                .thenReturn(Collections.singletonList(new Object[] {"RUNNING", "d".repeat(64)}));
        assertThatThrownBy(() -> service.accept(fixture())).isInstanceOf(ApiException.class);
        verify(em, never())
                .createNativeQuery(argThat(sql -> sql.contains("UPDATE paper_processing_runs")));
    }

    @Test
    void alreadyCompletedRunCannotBeOverwritten() throws Exception {
        when(query.getResultList())
                .thenReturn(Collections.singletonList(new Object[] {"READY", "a".repeat(64)}));
        assertThatThrownBy(() -> service.accept(fixture())).isInstanceOf(ApiException.class);
        verify(em, never())
                .createNativeQuery(argThat(sql -> sql.contains("UPDATE paper_processing_runs")));
    }

    @Test
    void sameMessageIdWithDifferentPayloadIsRejected() throws Exception {
        when(query.executeUpdate()).thenReturn(0);
        when(query.getSingleResult()).thenReturn("f".repeat(64));
        assertThatThrownBy(() -> service.accept(fixture())).isInstanceOf(ApiException.class);
        verify(em, never())
                .createNativeQuery(argThat(sql -> sql.contains("UPDATE paper_processing_runs")));
    }

    @Test
    void partialConversionKeepsPartialStatus() throws Exception {
        byte[] body =
                new String(fixture(), StandardCharsets.UTF_8)
                        .replace(
                                "\"conversionStatus\": \"success\"",
                                "\"conversionStatus\": \"partial_success\"")
                        .getBytes(StandardCharsets.UTF_8);
        assertThat(service.accept(body)).isTrue();
        verify(query, times(2)).setParameter("status", "PARTIAL");
    }

    @Test
    void nonJsonArtifactCannotBeUsedForBuild() throws Exception {
        rejectBeforeClaim(
                "\"contentType\": \"application/json\"", "\"contentType\": \"application/pdf\"");
    }

    @Test
    void invalidArtifactSizeCannotBeUsedForBuild() throws Exception {
        rejectBeforeClaim("\"sizeBytes\": 100", "\"sizeBytes\": 0");
    }

    @Test
    void crossProjectArtifactCannotBeUsedForBuild() throws Exception {
        rejectBeforeClaim(
                "projects/40000000-0000-4000-8000-000000000005/papers/",
                "projects/40000000-0000-4000-8000-000000000009/papers/");
    }

    @Test
    void unexpectedEnvelopeFieldIsRejected() throws Exception {
        rejectBeforeClaim("\"schemaVersion\": 1", "\"schemaVersion\": 1, \"unexpected\": true");
    }

    @Test
    void unexpectedDataFieldIsRejected() throws Exception {
        rejectBeforeClaim(
                "\"conversionStatus\": \"success\"",
                "\"conversionStatus\": \"success\", \"unexpected\": true");
    }

    @Test
    void unexpectedArtifactFieldIsRejected() throws Exception {
        rejectBeforeClaim("\"sizeBytes\": 100", "\"sizeBytes\": 100, \"unexpected\": true");
    }

    @Test
    void nonCanonicalArtifactFilenameIsRejected() throws Exception {
        rejectBeforeClaim("parse-artifact.json", "parse.json");
    }

    private void rejectBeforeClaim(String original, String replacement) throws Exception {
        byte[] body =
                new String(fixture(), StandardCharsets.UTF_8)
                        .replace(original, replacement)
                        .getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> service.accept(body)).isInstanceOf(ApiException.class);
        verifyNoInteractions(em);
    }

    private byte[] fixture() throws Exception {
        try (var stream = getClass().getResourceAsStream("/contracts/paper-processed-v1.json")) {
            return stream.readAllBytes();
        }
    }
}
