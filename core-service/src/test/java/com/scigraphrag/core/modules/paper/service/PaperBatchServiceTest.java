package com.scigraphrag.core.modules.paper.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import com.scigraphrag.core.modules.paper.dto.request.PaperImportRequest;
import com.scigraphrag.core.modules.paper.dto.request.PaperImportRequest.ImportMethod;
import com.scigraphrag.core.modules.paper.repository.PaperJpaRepository;
import com.scigraphrag.core.modules.paper.service.impl.PaperBatchServiceImpl;
import com.scigraphrag.core.modules.project.enums.ProjectStatus;
import com.scigraphrag.core.modules.project.service.ProjectService;
import com.scigraphrag.core.modules.project.service.ProjectService.MembershipView;
import com.scigraphrag.core.modules.project.service.ProjectService.ProjectView;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PaperBatchServiceTest {
    private final UUID actor = UUID.randomUUID();
    private final UUID project = UUID.randomUUID();
    private final ProjectService projects = mock(ProjectService.class);
    private final IdentityDirectoryService identities = mock(IdentityDirectoryService.class);
    private final PaperJpaRepository papers = mock(PaperJpaRepository.class);
    private final PaperBatchService service =
            new PaperBatchServiceImpl(
                    projects,
                    identities,
                    papers,
                    mock(com.scigraphrag.core.modules.audit.service.AuditService.class));
    private final List<PaperImportRequest> one =
            List.of(new PaperImportRequest(ImportMethod.DOI, "10.1234/paper"));

    @Test
    void rejectsEmptyOversizedAndInvalidImportsBeforePersistence() {
        for (var items :
                List.of(
                        List.<PaperImportRequest>of(),
                        Collections.nCopies(101, one.getFirst()),
                        List.of(new PaperImportRequest(ImportMethod.DOI, "invalid")))) {
            assertThatThrownBy(() -> service.create(actor, project, "bulk-key-1", items))
                    .isInstanceOf(ApiException.class);
        }
        verify(papers, never()).insertBatch(any(), any(), any(), any(), any());
    }

    @Test
    void acceptsExactlyOneHundredIndependentItems() {
        var items = Collections.nCopies(100, one.getFirst());
        service.create(actor, project, "bulk-key-100", items);
        verify(papers).insertBatch(any(), eq(project), eq(actor), eq("bulk-key-100"), any());
        verify(papers, org.mockito.Mockito.times(100))
                .insertBatchItem(
                        any(),
                        eq(project),
                        any(),
                        org.mockito.ArgumentMatchers.anyInt(),
                        eq("DOI"),
                        eq("10.1234/paper"));
    }

    @Test
    void sameKeyAndPayloadReturnsPriorBatch() {
        service.create(actor, project, "bulk-key-1", one);
        var ids = org.mockito.ArgumentCaptor.forClass(UUID.class);
        var hash = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(papers)
                .insertBatch(
                        ids.capture(), eq(project), eq(actor), eq("bulk-key-1"), hash.capture());
        var id = ids.getValue();
        var existing = mock(PaperJpaRepository.BatchKeyRow.class);
        when(existing.getId()).thenReturn(id);
        when(existing.getRequestHash()).thenReturn(hash.getValue());
        when(papers.findBatchByKey(project, "bulk-key-1")).thenReturn(existing);
        service.create(actor, project, "bulk-key-1", one);
        verify(papers, org.mockito.Mockito.times(2)).findBatch(project, id);
    }

    @Test
    void sameKeyDifferentPayloadConflicts() {
        var existing = mock(PaperJpaRepository.BatchKeyRow.class);
        when(existing.getRequestHash()).thenReturn("different");
        when(papers.findBatchByKey(project, "bulk-key-1")).thenReturn(existing);
        assertThatThrownBy(() -> service.create(actor, project, "bulk-key-1", one))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode())
                                        .isEqualTo(ErrorCode.IDEMPOTENCY_CONFLICT));
    }

    @Test
    void deniesCreateWithoutAuthoritativeProjectPermission() {
        doThrow(
                        new ApiException(
                                org.springframework.http.HttpStatus.FORBIDDEN,
                                ErrorCode.PERMISSION_DENIED,
                                "Forbidden"))
                .when(projects)
                .requirePaperIngestAccessForUpdate(actor, project);
        assertThatThrownBy(() -> service.create(actor, project, "bulk-key-1", one))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode())
                                        .isEqualTo(ErrorCode.PERMISSION_DENIED));
        verify(papers, never()).insertBatch(any(), any(), any(), any(), any());
    }

    @Test
    void deniesReadFromInactiveAccountBeforeBatchLookup() {
        assertThatThrownBy(() -> service.get(actor, project, UUID.randomUUID()))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error -> assertThat(error.errorCode()).isEqualTo(ErrorCode.ACCESS_DENIED));
        verify(papers, never()).findBatch(any(), any());
    }

    @Test
    void cancelDeniesInactiveAccountBeforeProjectOrBatchLookup() {
        assertThatThrownBy(() -> service.cancel(actor, project, UUID.randomUUID()))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error -> assertThat(error.errorCode()).isEqualTo(ErrorCode.ACCESS_DENIED));
        verify(projects, never()).getProject(any(), any());
        verify(papers, never()).findBatch(any(), any());
    }

    @Test
    void cancelDeniesMissingMembershipPermissionAndInactiveProject() {
        when(identities.isActive(actor)).thenReturn(true);
        ProjectView view = mock(ProjectView.class);
        when(projects.getProject(actor, project)).thenReturn(view);
        when(view.status()).thenReturn(ProjectStatus.ACTIVE);
        UUID batch = UUID.randomUUID();
        assertThatThrownBy(() -> service.cancel(actor, project, batch))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode())
                                        .isEqualTo(ErrorCode.PERMISSION_DENIED));
        MembershipView membership = mock(MembershipView.class);
        when(view.currentMembership()).thenReturn(membership);
        when(membership.effectivePermissions()).thenReturn(List.of());
        assertThatThrownBy(() -> service.cancel(actor, project, batch))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode())
                                        .isEqualTo(ErrorCode.PERMISSION_DENIED));
        when(view.status()).thenReturn(ProjectStatus.ARCHIVED);
        assertThatThrownBy(() -> service.cancel(actor, project, batch))
                .isInstanceOfSatisfying(
                        ApiException.class,
                        error ->
                                assertThat(error.errorCode())
                                        .isEqualTo(ErrorCode.PERMISSION_DENIED));
        verify(papers, never()).findBatch(any(), any());
    }
}
