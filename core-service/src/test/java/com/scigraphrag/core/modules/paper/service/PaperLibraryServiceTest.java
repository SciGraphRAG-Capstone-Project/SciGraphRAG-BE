package com.scigraphrag.core.modules.paper.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.integration.papersource.ArxivPdfRightsVerifier;
import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import com.scigraphrag.core.modules.paper.entity.*;
import com.scigraphrag.core.modules.paper.repository.PaperLibraryRepository;
import com.scigraphrag.core.modules.paper.service.impl.PaperLibraryServiceImpl;
import com.scigraphrag.core.modules.paper.service.port.PaperStoragePort;
import com.scigraphrag.core.modules.project.enums.*;
import com.scigraphrag.core.modules.project.service.ProjectService;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;

class PaperLibraryServiceTest {
    private final UUID actor = UUID.randomUUID();
    private final UUID project = UUID.randomUUID();
    private final UUID paperId = UUID.randomUUID();
    private final UUID memberId = UUID.randomUUID();
    private final IdentityDirectoryService identities = mock(IdentityDirectoryService.class);
    private final ProjectService projects = mock(ProjectService.class);
    private final PaperLibraryRepository library = mock(PaperLibraryRepository.class);
    private final AuditService audit = mock(AuditService.class);
    private final PaperStoragePort storage = mock(PaperStoragePort.class);
    private final ArxivPdfRightsVerifier rights = mock(ArxivPdfRightsVerifier.class);
    private final PaperLibraryService service =
            new PaperLibraryServiceImpl(projects, identities, library, audit, storage, rights);

    @Test
    void deniesInactiveAccountBeforePersistence() {
        assertThatThrownBy(() -> service.get(actor, project, paperId))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(projects, library);
    }

    @Test
    void listsForActiveMemberInArchivedProject() {
        authorize(ProjectStatus.ARCHIVED, ProjectRole.RESEARCHER, List.of("PROJECT_VIEW"));
        var filter =
                new PaperLibraryService.Filter(null, null, null, null, null, "ADDED_AT", "DESC");
        when(library.count(project, filter)).thenReturn(1L);
        Object[] entry = row(source(new byte[] {1}));
        when(library.list(project, 0, 20, filter))
                .thenReturn(java.util.Collections.singletonList(entry));
        assertThat(service.list(actor, project, 0, 20, filter).page().totalElements()).isEqualTo(1);
    }

    @Test
    void unlinkRequiresOwnerAndActiveProject() {
        authorize(ProjectStatus.ACTIVE, ProjectRole.RESEARCHER, List.of("PROJECT_VIEW"));
        assertThatThrownBy(() -> service.unlink(actor, project, paperId))
                .isInstanceOf(ApiException.class);
        authorize(
                ProjectStatus.ARCHIVED, ProjectRole.OWNER, List.of("PROJECT_VIEW", "PAPER_UNLINK"));
        assertThatThrownBy(() -> service.unlink(actor, project, paperId))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(library);
    }

    @Test
    void unlinkDeactivatesAndAudits() {
        authorize(ProjectStatus.ACTIVE, ProjectRole.OWNER, List.of("PROJECT_VIEW", "PAPER_UNLINK"));
        Object[] entry = row(source(new byte[] {1}));
        when(library.find(project, paperId)).thenReturn(entry);
        when(library.unlink(project, paperId)).thenReturn(true);
        assertThat(service.unlink(actor, project, paperId).id()).isEqualTo(paperId);
        verify(projects).requirePaperIngestAccessForUpdate(actor, project);
        verify(audit).record(actor, memberId, project, "PAPER_UNLINKED", "PAPER", paperId, null);
    }

    @Test
    void activeCuratorDownloadsHistoricalPreviewOnlyUpload() throws Exception {
        byte[] pdf = "%PDF-1.7".getBytes(StandardCharsets.US_ASCII);
        authorize(
                ProjectStatus.ACTIVE,
                ProjectRole.CURATOR,
                List.of("PROJECT_VIEW", "PAPER_CONTENT_DOWNLOAD"));
        PaperSourceEntity source = source(pdf);
        when(source.getAccessLevel()).thenReturn("PREVIEW_ONLY");
        Object[] entry = row(source);
        when(library.find(project, paperId)).thenReturn(entry);
        when(storage.read("private")).thenAnswer(ignored -> new ByteArrayInputStream(pdf));
        assertThat(service.content(actor, project, paperId, true)).isEqualTo(pdf);
        verifyNoInteractions(rights);
    }

    @Test
    void externalSourceRequiresCurrentMatchingRightsAndChecksum() throws Exception {
        byte[] pdf = "%PDF-1.7".getBytes(StandardCharsets.US_ASCII);
        String url = "https://arxiv.org/pdf/2501.12345v2";
        String license = "https://creativecommons.org/licenses/by/4.0";
        authorize(
                ProjectStatus.ACTIVE,
                ProjectRole.RESEARCHER,
                List.of("PROJECT_VIEW", "PAPER_CONTENT_DOWNLOAD"));
        PaperSourceEntity source = source(pdf);
        when(source.getMethod()).thenReturn("ARXIV_ID");
        when(source.getAccessLevel()).thenReturn("DOWNLOAD_ALLOWED");
        when(source.getFullTextSource()).thenReturn(url);
        when(source.getSourceVersion()).thenReturn("2501.12345v2");
        when(source.getLicenseId()).thenReturn("CC_BY");
        when(source.getLicenseUrl()).thenReturn(license);
        Object[] row = row(source);
        when(((PaperEntity) row[1]).getNormalizedArxivId()).thenReturn("2501.12345");
        when(library.find(project, paperId)).thenReturn(row);
        when(rights.verify(any())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.content(actor, project, paperId, true))
                .isInstanceOf(ApiException.class);
        when(rights.verify(any()))
                .thenReturn(
                        Optional.of(
                                new ArxivPdfRightsVerifier.AllowedPdf(
                                        URI.create(url), "2501.12345v2", "CC_BY", license)));
        when(storage.read("private")).thenAnswer(ignored -> new ByteArrayInputStream(pdf));
        assertThat(service.content(actor, project, paperId, true)).isEqualTo(pdf);
        when(storage.read("private"))
                .thenAnswer(ignored -> new ByteArrayInputStream(new byte[] {1}));
        assertThatThrownBy(() -> service.content(actor, project, paperId, true))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void externalContentPolicyDeniesMetadataOnlyAndPreviewDownload() {
        authorize(
                ProjectStatus.ACTIVE,
                ProjectRole.RESEARCHER,
                List.of("PROJECT_VIEW", "PAPER_CONTENT_VIEW", "PAPER_CONTENT_DOWNLOAD"));
        PaperSourceEntity source = source(new byte[] {1});
        when(source.getMethod()).thenReturn("ARXIV_ID");
        when(source.getAccessLevel()).thenReturn("METADATA_ONLY");
        Object[] entry = row(source);
        when(library.find(project, paperId)).thenReturn(entry);
        assertThatThrownBy(() -> service.content(actor, project, paperId, false))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("policy denies");

        when(source.getAccessLevel()).thenReturn("PREVIEW_ONLY");
        assertThatThrownBy(() -> service.content(actor, project, paperId, true))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("policy denies");
        verifyNoInteractions(rights, storage);
    }

    @Test
    void externalContentPolicyRequiresCompleteRightsMetadata() {
        authorize(
                ProjectStatus.ACTIVE,
                ProjectRole.RESEARCHER,
                List.of("PROJECT_VIEW", "PAPER_CONTENT_VIEW"));
        PaperSourceEntity source = source(new byte[] {1});
        when(source.getMethod()).thenReturn("ARXIV_ID");
        when(source.getAccessLevel()).thenReturn("PREVIEW_ONLY");
        Object[] entry = row(source);
        when(library.find(project, paperId)).thenReturn(entry);
        when(((PaperEntity) entry[1]).getNormalizedArxivId()).thenReturn("2501.12345");
        assertThatThrownBy(() -> service.content(actor, project, paperId, false))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("policy denies");

        when(source.getFullTextSource()).thenReturn("https://arxiv.org/pdf/2501.12345");
        when(source.getSourceVersion()).thenReturn("2501.12345");
        when(source.getLicenseId()).thenReturn("CC_BY");
        assertThatThrownBy(() -> service.content(actor, project, paperId, false))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("policy denies");
        verifyNoInteractions(rights, storage);
    }

    @Test
    void externalContentPolicyRejectsChangedRightsEvidence() {
        authorize(
                ProjectStatus.ACTIVE,
                ProjectRole.RESEARCHER,
                List.of("PROJECT_VIEW", "PAPER_CONTENT_DOWNLOAD"));
        PaperSourceEntity source = source(new byte[] {1});
        when(source.getMethod()).thenReturn("ARXIV_ID");
        when(source.getAccessLevel()).thenReturn("DOWNLOAD_ALLOWED");
        when(source.getFullTextSource()).thenReturn("https://arxiv.org/pdf/2501.12345");
        when(source.getSourceVersion()).thenReturn("2501.12345");
        when(source.getLicenseId()).thenReturn("CC_BY");
        when(source.getLicenseUrl()).thenReturn("https://license.example/by");
        Object[] entry = row(source);
        when(((PaperEntity) entry[1]).getNormalizedArxivId()).thenReturn("2501.12345");
        when(library.find(project, paperId)).thenReturn(entry);
        when(rights.verify(any()))
                .thenReturn(
                        Optional.of(
                                new ArxivPdfRightsVerifier.AllowedPdf(
                                        URI.create("https://arxiv.org/pdf/2501.12345"),
                                        "changed",
                                        "CC_BY",
                                        "https://license.example/by")));
        assertThatThrownBy(() -> service.content(actor, project, paperId, true))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("policy denies");
        when(rights.verify(any()))
                .thenReturn(
                        Optional.of(
                                new ArxivPdfRightsVerifier.AllowedPdf(
                                        URI.create("https://arxiv.org/pdf/2501.12345"),
                                        "2501.12345",
                                        "OTHER",
                                        "https://license.example/by")));
        assertThatThrownBy(() -> service.content(actor, project, paperId, true))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("policy denies");
        verifyNoInteractions(storage);
    }

    private void authorize(ProjectStatus status, ProjectRole role, List<String> permissions) {
        when(identities.isActive(actor)).thenReturn(true);
        var member =
                new ProjectService.MembershipView(
                        memberId,
                        project,
                        actor,
                        role,
                        MemberStatus.ACTIVE,
                        permissions,
                        Instant.EPOCH,
                        null);
        when(projects.getProject(actor, project))
                .thenReturn(
                        new ProjectService.ProjectView(
                                project,
                                "Project",
                                null,
                                status,
                                null,
                                member,
                                null,
                                null,
                                Instant.EPOCH,
                                Instant.EPOCH));
    }

    private Object[] row(PaperSourceEntity source) {
        ProjectPaperEntity occurrence = mock(ProjectPaperEntity.class);
        when(occurrence.getStatus()).thenReturn("READY");
        when(occurrence.getCreatedAt()).thenReturn(Instant.EPOCH);
        PaperEntity paper = mock(PaperEntity.class);
        when(paper.getId()).thenReturn(paperId);
        when(paper.getProjectId()).thenReturn(project);
        when(paper.getCanonicalTitle()).thenReturn("Paper");
        when(paper.getContentSha256()).thenReturn("0".repeat(64));
        when(paper.getCreatedAt()).thenReturn(Instant.EPOCH);
        when(paper.getMetadataSnapshot()).thenReturn(Map.of());
        return new Object[] {occurrence, paper, source};
    }

    private PaperSourceEntity source(byte[] pdf) {
        PaperSourceEntity source = mock(PaperSourceEntity.class);
        when(source.getMethod()).thenReturn("UPLOAD_PDF");
        when(source.getFinalObjectKey()).thenReturn("private");
        when(source.getSizeBytes()).thenReturn((long) pdf.length);
        try {
            when(source.getSha256())
                    .thenReturn(
                            HexFormat.of()
                                    .formatHex(MessageDigest.getInstance("SHA-256").digest(pdf)));
        } catch (Exception impossible) {
            throw new AssertionError(impossible);
        }
        return source;
    }
}
