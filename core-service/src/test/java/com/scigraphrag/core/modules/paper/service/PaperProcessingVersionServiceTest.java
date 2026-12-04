package com.scigraphrag.core.modules.paper.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import com.scigraphrag.core.modules.project.enums.MemberStatus;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import com.scigraphrag.core.modules.project.enums.ProjectStatus;
import com.scigraphrag.core.modules.project.service.ProjectService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PaperProcessingVersionServiceTest {
    @Test
    void returnsCompleteProcessingVersionMetadata() {
        EntityManager em = mock(EntityManager.class);
        Query linkedPaper = mock(Query.class);
        Query versions = mock(Query.class);
        IdentityDirectoryService identities = mock(IdentityDirectoryService.class);
        ProjectService projects = mock(ProjectService.class);
        UUID actorId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID paperId = UUID.randomUUID();
        UUID sourceId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        UUID previousId = UUID.randomUUID();
        OffsetDateTime started = OffsetDateTime.parse("2026-11-30T09:00:00+07:00");
        OffsetDateTime completed = OffsetDateTime.parse("2026-11-30T09:02:05+07:00");

        when(identities.isActive(actorId)).thenReturn(true);
        when(projects.getProject(actorId, projectId)).thenReturn(project(actorId, projectId));
        when(em.createNativeQuery(anyString())).thenReturn(linkedPaper, versions);
        when(linkedPaper.setParameter(anyString(), any())).thenReturn(linkedPaper);
        when(versions.setParameter(anyString(), any())).thenReturn(versions);
        when(linkedPaper.getResultList())
                .thenReturn(
                        Collections.singletonList(
                                new Object[] {
                                    sourceId, "papers/source.pdf", "a".repeat(64), 1024L
                                }));
        when(versions.getResultList())
                .thenReturn(
                        Collections.singletonList(
                                new Object[] {
                                    versionId,
                                    projectId,
                                    paperId,
                                    sourceId,
                                    3,
                                    UUID.randomUUID(),
                                    "docling-v2",
                                    "b".repeat(64),
                                    "READY",
                                    previousId,
                                    "c".repeat(64),
                                    "d".repeat(64),
                                    "en",
                                    true,
                                    "[\"OCR_WARNING\"]",
                                    started,
                                    completed
                                }));
        var service =
                new PaperProcessingVersionService(
                        em,
                        new ObjectMapper(),
                        identities,
                        projects,
                        mock(PaperProcessingCommandService.class),
                        mock(AuditService.class));

        var result = service.list(actorId, projectId, paperId).getFirst();

        assertThat(result.id()).isEqualTo(versionId);
        assertThat(result.versionNumber()).isEqualTo(3);
        assertThat(result.previousProcessingVersionId()).isEqualTo(previousId);
        assertThat(result.configurationId()).isEqualTo("docling-v2");
        assertThat(result.parseArtifact().available()).isTrue();
        assertThat(result.chunkArtifact().available()).isTrue();
        assertThat(result.language()).isEqualTo("en");
        assertThat(result.machineReadable()).isTrue();
        assertThat(result.issueCodes()).containsExactly("OCR_WARNING");
        assertThat(result.durationSeconds()).isEqualTo(125L);
    }

    @Test
    void deniesInactiveAccountBeforeProjectLookup() {
        UUID actor = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        var projects = mock(ProjectService.class);
        var service =
                service(mock(EntityManager.class), mock(IdentityDirectoryService.class), projects);

        assertThatThrownBy(() -> service.list(actor, projectId, UUID.randomUUID()))
                .isInstanceOf(com.scigraphrag.core.common.exception.ApiException.class);
        org.mockito.Mockito.verifyNoInteractions(projects);
    }

    @Test
    void archivedProjectCanReadButCannotStartReprocessing() {
        UUID actor = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID paperId = UUID.randomUUID();
        var identities = mock(IdentityDirectoryService.class);
        var projects = mock(ProjectService.class);
        var em = mock(EntityManager.class);
        Query linked = mock(Query.class);
        when(identities.isActive(actor)).thenReturn(true);
        when(projects.getProject(actor, projectId))
                .thenReturn(
                        project(
                                actor,
                                projectId,
                                ProjectStatus.ARCHIVED,
                                List.of("PROJECT_VIEW", "PAPER_REPROCESS")));
        when(em.createNativeQuery(anyString())).thenReturn(linked);
        when(linked.setParameter(anyString(), any())).thenReturn(linked);
        when(linked.getResultList()).thenReturn(List.of());
        var service = service(em, identities, projects);

        assertThatThrownBy(() -> service.list(actor, projectId, paperId))
                .isInstanceOf(com.scigraphrag.core.common.exception.ApiException.class)
                .hasMessageContaining("Paper was not found");
        assertThatThrownBy(
                        () ->
                                service.reprocess(
                                        actor, projectId, paperId, UUID.randomUUID(), "key"))
                .isInstanceOf(com.scigraphrag.core.common.exception.ApiException.class)
                .hasMessageContaining("access denied");
    }

    @Test
    void deniesMemberWithoutViewOrReprocessPermission() {
        UUID actor = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID paperId = UUID.randomUUID();
        var identities = mock(IdentityDirectoryService.class);
        var projects = mock(ProjectService.class);
        when(identities.isActive(actor)).thenReturn(true);
        when(projects.getProject(actor, projectId))
                .thenReturn(
                        project(actor, projectId, ProjectStatus.ACTIVE, List.of()),
                        project(actor, projectId, ProjectStatus.ACTIVE, List.of("PROJECT_VIEW")));
        var service = service(mock(EntityManager.class), identities, projects);

        assertThatThrownBy(() -> service.list(actor, projectId, paperId))
                .isInstanceOf(com.scigraphrag.core.common.exception.ApiException.class)
                .hasMessageContaining("access denied");
        assertThatThrownBy(
                        () ->
                                service.reprocess(
                                        actor, projectId, paperId, UUID.randomUUID(), "key"))
                .isInstanceOf(com.scigraphrag.core.common.exception.ApiException.class)
                .hasMessageContaining("access denied");
    }

    private static PaperProcessingVersionService service(
            EntityManager em, IdentityDirectoryService identities, ProjectService projects) {
        return new PaperProcessingVersionService(
                em,
                new ObjectMapper(),
                identities,
                projects,
                mock(PaperProcessingCommandService.class),
                mock(AuditService.class));
    }

    private static ProjectService.ProjectView project(UUID actorId, UUID projectId) {
        return project(actorId, projectId, ProjectStatus.ACTIVE, List.of("PROJECT_VIEW"));
    }

    private static ProjectService.ProjectView project(
            UUID actorId, UUID projectId, ProjectStatus status, List<String> permissions) {
        var membership =
                new ProjectService.MembershipView(
                        UUID.randomUUID(),
                        projectId,
                        actorId,
                        ProjectRole.RESEARCHER,
                        MemberStatus.ACTIVE,
                        permissions,
                        null,
                        null);
        return new ProjectService.ProjectView(
                projectId, "Project", null, status, actorId, membership, null, null, null, null);
    }
}
