package com.scigraphrag.core.modules.project.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.scigraphrag.core.common.exception.ApiException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class InvitationConcurrencyServiceTest {
    @Test
    void verifiesExactlyOneClaimedRow() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        InvitationConcurrencyService service = new InvitationConcurrencyService(jdbc);
        when(jdbc.update(anyString(), any(Object[].class)))
                .thenReturn(1)
                .thenReturn(0)
                .thenReturn(2);

        assertThat(service.acceptInvitation(UUID.randomUUID(), UUID.randomUUID())).isEqualTo(1);
        assertThatThrownBy(() -> service.acceptInvitation(UUID.randomUUID(), UUID.randomUUID()))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.acceptInvitation(UUID.randomUUID(), UUID.randomUUID()))
                .isInstanceOf(ApiException.class);
    }
}
