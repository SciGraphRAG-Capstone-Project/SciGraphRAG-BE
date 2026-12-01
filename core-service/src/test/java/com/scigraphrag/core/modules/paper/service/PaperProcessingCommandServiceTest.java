package com.scigraphrag.core.modules.paper.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.config.paper.PaperProcessingProperties;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class PaperProcessingCommandServiceTest {
    @Test
    void storesRunAndNeutralOutboxCommandAtomically() throws Exception {
        EntityManager em = mock(EntityManager.class);
        Query query = mock(Query.class);
        when(em.createNativeQuery(anyString())).thenReturn(query);
        when(query.setParameter(anyString(), any())).thenReturn(query);
        when(query.getResultList()).thenReturn(List.of(UUID.randomUUID()));
        when(query.executeUpdate()).thenReturn(1);
        var service =
                new PaperProcessingCommandService(
                        em,
                        new ObjectMapper(),
                        new PaperProcessingProperties(
                                "docling-semantic-v1", 1000, 100, 180, 4000, 400, 0.35, "und"),
                        Clock.fixed(Instant.parse("2026-11-26T00:00:00Z"), ZoneOffset.UTC));
        UUID projectId = UUID.randomUUID();
        UUID paperId = UUID.randomUUID();
        UUID sourceId = UUID.randomUUID();
        String key =
                "projects/"
                        + projectId
                        + "/papers/"
                        + paperId
                        + "/sources/"
                        + sourceId
                        + "/source.pdf";

        UUID runId =
                service.schedule(
                        projectId, paperId, sourceId, key, "a".repeat(64), 128, UUID.randomUUID());

        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(query, times(1))
                .setParameter(org.mockito.ArgumentMatchers.eq("payload"), payload.capture());
        var json = new ObjectMapper().readTree((String) payload.getValue());
        assertThat(json.required("messageType").asText()).isEqualTo("PROCESS_PAPER");
        assertThat(json.required("aggregateId").asText()).isEqualTo(runId.toString());
        assertThat(json.at("/data/sourceObject/key").asText()).isEqualTo(key);
        assertThat(json.at("/data/chunking/sourceLanguage").asText()).isEqualTo("und");
        assertThat(json.at("/data/previousProcessingRunId").isNull()).isTrue();
        verify(query).setParameter("eventType", "PROCESS_PAPER");
        verify(query, times(2)).executeUpdate();
    }

    @Test
    void storesReprocessCommandWhenPreviousRunIsPresent() throws Exception {
        EntityManager em = mock(EntityManager.class);
        Query query = mock(Query.class);
        when(em.createNativeQuery(anyString())).thenReturn(query);
        when(query.setParameter(anyString(), any())).thenReturn(query);
        when(query.getResultList()).thenReturn(List.of(UUID.randomUUID()));
        when(query.executeUpdate()).thenReturn(1);
        var service =
                new PaperProcessingCommandService(
                        em,
                        new ObjectMapper(),
                        new PaperProcessingProperties(
                                "docling-semantic-v1", 1000, 100, 180, 4000, 400, 0.35, "und"),
                        Clock.fixed(Instant.parse("2026-11-26T00:00:00Z"), ZoneOffset.UTC));
        UUID projectId = UUID.randomUUID();
        UUID paperId = UUID.randomUUID();
        UUID sourceId = UUID.randomUUID();
        UUID previousRunId = UUID.randomUUID();
        String key =
                "projects/"
                        + projectId
                        + "/papers/"
                        + paperId
                        + "/sources/"
                        + sourceId
                        + "/source.pdf";

        UUID runId =
                service.schedule(
                        projectId,
                        paperId,
                        sourceId,
                        key,
                        "a".repeat(64),
                        128,
                        UUID.randomUUID(),
                        previousRunId,
                        "reprocess-request");

        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(query).setParameter(org.mockito.ArgumentMatchers.eq("payload"), payload.capture());
        var json = new ObjectMapper().readTree((String) payload.getValue());
        assertThat(json.required("messageType").asText()).isEqualTo("REPROCESS_PAPER");
        assertThat(json.required("aggregateId").asText()).isEqualTo(runId.toString());
        assertThat(json.at("/data/previousProcessingRunId").asText())
                .isEqualTo(previousRunId.toString());
        assertThat(json.required("idempotencyKey").asText()).startsWith("reprocess:");
        verify(query).setParameter("eventType", "REPROCESS_PAPER");
        verify(query, times(2)).executeUpdate();
    }
}
