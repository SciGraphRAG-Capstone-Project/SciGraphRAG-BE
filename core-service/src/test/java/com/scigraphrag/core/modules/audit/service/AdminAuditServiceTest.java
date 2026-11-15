package com.scigraphrag.core.modules.audit.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.scigraphrag.core.modules.audit.repository.AuditEventJpaRepository;
import com.scigraphrag.core.modules.audit.service.impl.AdminAuditServiceImpl;
import com.scigraphrag.core.modules.authorization.service.SystemAuthorizationService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

class AdminAuditServiceTest {
    @Test
    void requiresAdminAndReturnsPaginatedEvents() {
        UUID actor = UUID.randomUUID();
        SystemAuthorizationService authorization = mock(SystemAuthorizationService.class);
        AuditEventJpaRepository repository = mock(AuditEventJpaRepository.class);
        when(repository.search(isNull(), isNull(), isNull(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of()));

        var result =
                new AdminAuditServiceImpl(authorization, repository)
                        .list(actor, 0, 20, null, null, null);

        assertThat(result.items()).isEmpty();
        verify(authorization).requireAdministrator(actor);
    }
}
