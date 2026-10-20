package com.scigraphrag.core.modules.graph.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.scigraphrag.core.common.exception.ApiException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class GraphActivationServiceTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final GraphActivationService service = new GraphActivationService(jdbc);

    @Test
    void activatesOnlyOneReadyBuild() {
        when(jdbc.queryForObject(anyString(), eq(Integer.class), any(), any())).thenReturn(1);
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);

        assertThat(service.activateReadyBuild(UUID.randomUUID(), UUID.randomUUID())).isEqualTo(1);
    }

    @Test
    void rejectsMissingOrNonReadyAndConflictingBuild() {
        when(jdbc.queryForObject(anyString(), eq(Integer.class), any(), any()))
                .thenReturn(null)
                .thenReturn(0)
                .thenReturn(1);
        assertThatThrownBy(() -> service.activateReadyBuild(UUID.randomUUID(), UUID.randomUUID()))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.activateReadyBuild(UUID.randomUUID(), UUID.randomUUID()))
                .isInstanceOf(ApiException.class);
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1, 0);
        assertThatThrownBy(() -> service.activateReadyBuild(UUID.randomUUID(), UUID.randomUUID()))
                .isInstanceOf(ApiException.class);
    }
}
