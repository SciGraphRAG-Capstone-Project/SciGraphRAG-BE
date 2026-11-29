package com.scigraphrag.core.modules.graph.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.common.exception.ApiException;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PaperProcessingFailedResultServiceTest {
    private final EntityManager em = mock(EntityManager.class);
    private final Query query = mock(Query.class);
    private final PaperProcessingFailedResultService service =
            new PaperProcessingFailedResultService(em, new ObjectMapper());

    @BeforeEach
    void prepare() {
        when(em.createNativeQuery(anyString())).thenReturn(query);
        when(query.setParameter(anyString(), any())).thenReturn(query);
        when(query.executeUpdate()).thenReturn(1);
    }

    @Test
    void registeredRunIsFailedAndAudited() throws Exception {
        assertThat(service.accept(fixture())).isTrue();
        verify(em).createNativeQuery(argThat(sql -> sql.contains("UPDATE paper_processing_runs")));
        verify(em).createNativeQuery(argThat(sql -> sql.contains("UPDATE project_papers")));
        verify(em).createNativeQuery(argThat(sql -> sql.contains("UPDATE inbox_events")));
        verify(em).createNativeQuery(argThat(sql -> sql.contains("INSERT INTO audit_events")));
    }

    @Test
    void exactRedeliveryDoesNotReapplyFailure() throws Exception {
        byte[] body = fixture();
        when(query.executeUpdate()).thenReturn(0);
        when(query.getSingleResult())
                .thenReturn(
                        HexFormat.of()
                                .formatHex(MessageDigest.getInstance("SHA-256").digest(body)));

        assertThat(service.accept(body)).isFalse();
        verify(em, never())
                .createNativeQuery(argThat(sql -> sql.contains("UPDATE paper_processing_runs")));
    }

    @Test
    void messageIdentityConflictIsRejected() throws Exception {
        when(query.executeUpdate()).thenReturn(0);
        when(query.getSingleResult()).thenReturn("f".repeat(64));
        assertThatThrownBy(() -> service.accept(fixture())).isInstanceOf(ApiException.class);
    }

    @Test
    void failureCannotMutateMissingOrTerminalRun() throws Exception {
        when(query.executeUpdate()).thenReturn(1, 0);
        assertThatThrownBy(() -> service.accept(fixture())).isInstanceOf(ApiException.class);
    }

    @Test
    void malformedJsonIsRejectedBeforeInboxClaim() {
        assertThatThrownBy(() -> service.accept("{".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(em);
    }

    @Test
    void wrongEnvelopeContractIsRejected() throws Exception {
        rejectBeforeClaim("\"OPERATION_FAILED\"", "\"PAPER_PROCESSED\"");
        rejectBeforeClaim("\"schemaVersion\": 1", "\"schemaVersion\": 2");
        rejectBeforeClaim("\"producer\": \"ai-worker\"", "\"producer\": \"core\"");
        rejectBeforeClaim("\"schemaVersion\": 1", "\"schemaVersion\": 1, \"unexpected\": true");
    }

    @Test
    void invalidEnvelopeValuesAreRejected() throws Exception {
        rejectBeforeClaim("2026-11-25T00:01:00Z", "not-an-instant");
        rejectBeforeClaim("40000000-0000-4000-8000-000000000009", "not-a-message-uuid");
        rejectBeforeClaim("paper-processing-1:OPERATION_FAILED", "x".repeat(256));
    }

    @Test
    void wrongLineageAndDataShapeAreRejected() throws Exception {
        rejectBeforeClaim(
                "\"aggregateId\": \"40000000-0000-4000-8000-000000000004\"",
                "\"aggregateId\": \"40000000-0000-4000-8000-000000000099\"");
        rejectBeforeClaim("\"retryable\": false", "\"retryable\": false, \"unexpected\": true");
    }

    @Test
    void retryableOrInvalidFailureValuesAreRejected() throws Exception {
        rejectBeforeClaim("\"retryable\": false", "\"retryable\": true");
        rejectBeforeClaim("\"retryable\": false", "\"retryable\": \"false\"");
        rejectBeforeClaim("\"code\": \"RETRY_EXHAUSTED\"", "\"code\": \"\"");
        rejectBeforeClaim("RETRY_EXHAUSTED", "x".repeat(121));
        rejectBeforeClaim(
                "Paper processing exhausted the approved retry schedule", "x".repeat(501));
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
        try (var stream =
                getClass().getResourceAsStream("/contracts/paper-processing-failed-v1.json")) {
            return stream.readAllBytes();
        }
    }
}
