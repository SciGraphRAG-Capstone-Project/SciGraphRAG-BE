package com.scigraphrag.core.modules.paper.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import com.scigraphrag.core.modules.paper.service.impl.PaperSearchServiceImpl;
import com.scigraphrag.core.modules.paper.service.port.PaperSourcePort;
import com.scigraphrag.core.modules.project.enums.MemberStatus;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import com.scigraphrag.core.modules.project.enums.ProjectStatus;
import com.scigraphrag.core.modules.project.service.ProjectService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PaperSearchServiceTest {
    private final UUID actor = UUID.randomUUID();
    private final UUID project = UUID.randomUUID();
    private final IdentityDirectoryService identities = mock(IdentityDirectoryService.class);
    private final ProjectService projects = mock(ProjectService.class);
    private final PaperSourcePort source = mock(PaperSourcePort.class);
    private final PaperSearchService service =
            new PaperSearchServiceImpl(identities, projects, source);
    private final PaperSourcePort.PaperSearchQuery query =
            new PaperSourcePort.PaperSearchQuery("graph", null, null, List.of());

    @Test
    void searchesOnlyForActiveAuthorizedProjectMember() {
        when(identities.isActive(actor)).thenReturn(true);
        when(projects.getProject(actor, project))
                .thenReturn(view(ProjectStatus.ACTIVE, List.of("PAPER_SEARCH")));
        when(source.search(query)).thenReturn(List.of());

        assertThat(service.search(actor, project, query)).isEmpty();
    }

    @Test
    void deniesInactiveAccountAndMemberWithoutPermissionBeforeProviderCall() {
        assertThatThrownBy(() -> service.search(actor, project, query))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(projects, source);

        when(identities.isActive(actor)).thenReturn(true);
        when(projects.getProject(actor, project)).thenReturn(view(ProjectStatus.ACTIVE, List.of()));
        assertThatThrownBy(() -> service.search(actor, project, query))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(source);
    }

    @Test
    void deniesArchivedProjectBeforeProviderCall() {
        when(identities.isActive(actor)).thenReturn(true);
        when(projects.getProject(actor, project))
                .thenReturn(view(ProjectStatus.ARCHIVED, List.of("PAPER_SEARCH")));
        assertThatThrownBy(() -> service.search(actor, project, query))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(source);
    }

    private ProjectService.ProjectView view(ProjectStatus status, List<String> permissions) {
        return new ProjectService.ProjectView(
                project,
                "Research",
                null,
                status,
                UUID.randomUUID(),
                new ProjectService.MembershipView(
                        UUID.randomUUID(),
                        project,
                        actor,
                        ProjectRole.RESEARCHER,
                        MemberStatus.ACTIVE,
                        permissions,
                        null,
                        null),
                null,
                null,
                null,
                null);
    }
}
