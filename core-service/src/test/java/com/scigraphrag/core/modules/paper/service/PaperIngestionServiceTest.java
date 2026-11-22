package com.scigraphrag.core.modules.paper.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.integration.papersource.ArxivPdfDownloader;
import com.scigraphrag.core.integration.papersource.ArxivPdfRightsVerifier;
import com.scigraphrag.core.integration.papersource.ArxivPdfRightsVerifier.AllowedPdf;
import com.scigraphrag.core.integration.papersource.PaperSourceTransientException;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import com.scigraphrag.core.modules.paper.enums.PaperIngestionMethod;
import com.scigraphrag.core.modules.paper.repository.PaperJpaRepository;
import com.scigraphrag.core.modules.paper.service.impl.PaperIngestionServiceImpl;
import com.scigraphrag.core.modules.paper.service.port.PaperSourcePort;
import com.scigraphrag.core.modules.paper.service.port.PaperSourcePort.PaperSourceRecord;
import com.scigraphrag.core.modules.project.enums.MemberStatus;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import com.scigraphrag.core.modules.project.enums.ProjectStatus;
import com.scigraphrag.core.modules.project.service.ProjectService;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class PaperIngestionServiceTest {
    private final UUID actor = UUID.randomUUID();
    private final UUID project = UUID.randomUUID();
    private final UUID run = UUID.randomUUID();
    private final IdentityDirectoryService identities = mock(IdentityDirectoryService.class);
    private final ProjectService projects = mock(ProjectService.class);
    private final PaperSourcePort source = mock(PaperSourcePort.class);
    private final ArxivPdfRightsVerifier rights = mock(ArxivPdfRightsVerifier.class);
    private final ArxivPdfDownloader downloader = mock(ArxivPdfDownloader.class);
    private final PaperFinalizationService finalization = mock(PaperFinalizationService.class);
    private final PaperJpaRepository papers = mock(PaperJpaRepository.class);
    private final PaperIngestionService service =
            new PaperIngestionServiceImpl(
                    identities, projects, source, rights, downloader, finalization, papers);

    @Test
    void importsApprovedArxivVersionWithSourceRightsSnapshot() throws Exception {
        authorize();
        var selected = new PaperImportReference(PaperIngestionMethod.ARXIV_ID, "2401.00001");
        var paper =
                new PaperSourceRecord(
                        "s2-1",
                        "Graph Study",
                        "10.1234/example",
                        "2401.00001",
                        2024,
                        "https://arxiv.org/pdf/2401.00001",
                        "CCBY");
        var allowed =
                new AllowedPdf(
                        URI.create("https://arxiv.org/pdf/2401.00001v2"),
                        "2401.00001v2",
                        "CC_BY",
                        "https://creativecommons.org/licenses/by/4.0/");
        when(source.resolve(selected)).thenReturn(Optional.of(paper));
        when(rights.verify(paper)).thenReturn(Optional.of(allowed));
        when(downloader.open(allowed)).thenReturn(new ByteArrayInputStream(new byte[] {1}));
        when(papers.findRunId(project, "paper-key-1")).thenReturn(run);

        var result =
                service.importPaper(
                        actor, project, "paper-key-1", PaperIngestionMethod.ARXIV_ID, "2401.00001");

        assertThat(result.ingestionRunId()).isEqualTo(run);
        var input = ArgumentCaptor.forClass(PaperFinalizationService.PaperInput.class);
        verify(finalization).finalizePaper(input.capture(), any());
        assertThat(input.getValue().provider()).isEqualTo("SEMANTIC_SCHOLAR");
        assertThat(input.getValue().sourceVersion()).isEqualTo("2401.00001v2");
        assertThat(input.getValue().licenseId()).isEqualTo("CC_BY");
    }

    @Test
    void doesNotCallExternalProviderForUnauthorizedActor() {
        assertThatThrownBy(
                        () ->
                                service.importPaper(
                                        actor,
                                        project,
                                        "paper-key-1",
                                        PaperIngestionMethod.DOI,
                                        "10.1234/example"))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(projects, source, rights, downloader, finalization);
    }

    @Test
    void rejectsUnapprovedRightsBeforeDownloadOrFinalization() {
        authorize();
        var selected = new PaperImportReference(PaperIngestionMethod.ARXIV_ID, "2401.00001");
        var paper =
                new PaperSourceRecord("s2-1", "Graph Study", null, "2401.00001", 2024, null, null);
        when(source.resolve(selected)).thenReturn(Optional.of(paper));
        when(rights.verify(paper)).thenReturn(Optional.empty());

        assertThatThrownBy(
                        () ->
                                service.importPaper(
                                        actor,
                                        project,
                                        "paper-key-1",
                                        PaperIngestionMethod.ARXIV_ID,
                                        "2401.00001"))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(downloader, finalization);
    }

    @Test
    void uploadRequiresAttestationBeforeFinalization() {
        authorize();
        assertThatThrownBy(
                        () ->
                                service.upload(
                                        actor,
                                        project,
                                        "paper-key-1",
                                        "v1",
                                        false,
                                        "DOWNLOAD_ALLOWED",
                                        new ByteArrayInputStream(new byte[] {1})))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(finalization);
    }

    @Test
    void uploadsAttestedPdfAndReturnsDurableRun() throws Exception {
        authorize();
        when(papers.findRunId(project, "paper-key-1")).thenReturn(run);
        var result =
                service.upload(
                        actor,
                        project,
                        "paper-key-1",
                        "v1",
                        true,
                        "PREVIEW_ONLY",
                        new ByteArrayInputStream(new byte[] {1}));
        assertThat(result.ingestionRunId()).isEqualTo(run);
        assertThat(result.status()).isEqualTo("READY");
        var input = ArgumentCaptor.forClass(PaperFinalizationService.PaperInput.class);
        verify(finalization).finalizePaper(input.capture(), any());
        assertThat(input.getValue().rightsBasis()).isEqualTo("UPLOADER_ATTESTATION");
    }

    @Test
    void rejectsUnknownAttestationAccessLevel() {
        authorize();
        assertThatThrownBy(
                        () ->
                                service.upload(
                                        actor,
                                        project,
                                        "paper-key-1",
                                        "v1",
                                        true,
                                        "PUBLIC",
                                        new ByteArrayInputStream(new byte[] {1})))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(finalization);
    }

    @Test
    void mapsProviderOutageToRetrievalFailureWithoutDownload() {
        authorize();
        when(source.resolve(new PaperImportReference(PaperIngestionMethod.DOI, "10.1234/example")))
                .thenThrow(new PaperSourceTransientException("unavailable"));
        assertThatThrownBy(
                        () ->
                                service.importPaper(
                                        actor,
                                        project,
                                        "paper-key-1",
                                        PaperIngestionMethod.DOI,
                                        "10.1234/example"))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(rights, downloader, finalization);
    }

    @Test
    void refusesProviderIdentifierMismatch() {
        authorize();
        var selected = new PaperImportReference(PaperIngestionMethod.DOI, "10.1234/example");
        when(source.resolve(selected))
                .thenReturn(
                        Optional.of(
                                new PaperSourceRecord(
                                        "s2-1",
                                        "Graph Study",
                                        "10.1234/other",
                                        "2401.00001",
                                        2024,
                                        "https://arxiv.org/pdf/2401.00001",
                                        "CCBY")));
        assertThatThrownBy(
                        () ->
                                service.importPaper(
                                        actor,
                                        project,
                                        "paper-key-1",
                                        PaperIngestionMethod.DOI,
                                        "10.1234/example"))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(rights, downloader, finalization);
    }

    @Test
    void doesNotConvertInvalidInputToProviderLookup() {
        authorize();
        assertThatThrownBy(
                        () ->
                                service.importPaper(
                                        actor,
                                        project,
                                        "paper-key-1",
                                        PaperIngestionMethod.DOI,
                                        "invalid"))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(source, rights, downloader, finalization);
    }

    @Test
    void reportsApprovedPdfDownloadFailureWithoutFinalization() throws Exception {
        authorize();
        var selected = new PaperImportReference(PaperIngestionMethod.ARXIV_ID, "2401.00001");
        var paper =
                new PaperSourceRecord(
                        "s2-1",
                        "Graph Study",
                        null,
                        "2401.00001",
                        2024,
                        "https://arxiv.org/pdf/2401.00001",
                        "CCBY");
        var allowed =
                new AllowedPdf(
                        URI.create("https://arxiv.org/pdf/2401.00001v2"),
                        "2401.00001v2",
                        "CC_BY",
                        "https://creativecommons.org/licenses/by/4.0/");
        when(source.resolve(selected)).thenReturn(Optional.of(paper));
        when(rights.verify(paper)).thenReturn(Optional.of(allowed));
        when(downloader.open(allowed)).thenThrow(new IOException("network outage"));

        assertThatThrownBy(
                        () ->
                                service.importPaper(
                                        actor,
                                        project,
                                        "paper-key-1",
                                        PaperIngestionMethod.ARXIV_ID,
                                        "2401.00001"))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(finalization);
    }

    private void authorize() {
        when(identities.isActive(actor)).thenReturn(true);
        when(projects.getProject(actor, project))
                .thenReturn(
                        new ProjectService.ProjectView(
                                project,
                                "Research",
                                null,
                                ProjectStatus.ACTIVE,
                                UUID.randomUUID(),
                                new ProjectService.MembershipView(
                                        UUID.randomUUID(),
                                        project,
                                        actor,
                                        ProjectRole.RESEARCHER,
                                        MemberStatus.ACTIVE,
                                        List.of("PAPER_INGEST"),
                                        null,
                                        null),
                                null,
                                null,
                                null,
                                null));
    }
}
