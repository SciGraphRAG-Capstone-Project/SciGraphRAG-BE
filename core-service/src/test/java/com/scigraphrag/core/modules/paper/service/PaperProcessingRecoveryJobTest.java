package com.scigraphrag.core.modules.paper.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scigraphrag.core.config.paper.PaperProcessingProperties;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

class PaperProcessingRecoveryJobTest {
    @Test
    void failsStrandedRunsAfterAGenerousMultipleOfTheProcessingTimeout() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.update(anyString(), org.mockito.ArgumentMatchers.anyLong())).thenReturn(3);
        var properties =
                new PaperProcessingProperties(
                        "docling-semantic-v1", 1000, 100, 180, 4000, 400, 0.35, "und");

        new PaperProcessingRecoveryJob(jdbc, properties).failStrandedRuns();

        ArgumentCaptor<Long> staleAfter = ArgumentCaptor.forClass(Long.class);
        verify(jdbc).update(anyString(), staleAfter.capture());
        assertThat(staleAfter.getValue()).isEqualTo(1800L);
        verify(jdbc).update(org.mockito.ArgumentMatchers.contains("UPDATE project_papers"));
    }
}
