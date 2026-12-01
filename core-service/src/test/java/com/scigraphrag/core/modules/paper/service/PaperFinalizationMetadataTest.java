package com.scigraphrag.core.modules.paper.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import com.scigraphrag.core.modules.paper.entity.PaperEntity;
import com.scigraphrag.core.modules.paper.service.PaperCommitService.CommitResult;
import com.scigraphrag.core.modules.paper.service.PaperFinalizationService.PaperInput;
import com.scigraphrag.core.modules.paper.service.impl.PaperFinalizationServiceImpl;
import com.scigraphrag.core.modules.paper.service.port.PaperStoragePort;
import com.scigraphrag.core.modules.project.enums.ProjectStatus;
import com.scigraphrag.core.modules.project.service.ProjectService;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

class PaperFinalizationMetadataTest {
    @Test
    void sameHashEnrichmentFillsMissingMetadataWithoutOverwritingExistingValues() {
        PaperEntity paper =
                PaperEntity.create(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "Paper",
                        "a".repeat(64),
                        null,
                        null,
                        null,
                        null,
                        Map.of("title", "Paper"),
                        null,
                        null,
                        null,
                        null,
                        Instant.EPOCH);

        paper.enrichMissingMetadata(
                "10.5555/original",
                "2601.01234",
                "semantic_scholar",
                "provider-1",
                2026,
                List.of("Ada Researcher"),
                "Journal",
                "Abstract",
                Map.of("doi", "10.5555/original"));
        paper.enrichMissingMetadata(
                "10.5555/conflict",
                "2601.99999",
                "other",
                "provider-2",
                2025,
                List.of("Other Author"),
                "Other Journal",
                "Other Abstract",
                Map.of("doi", "10.5555/conflict"));

        assertThat(paper.getNormalizedDoi()).isEqualTo("10.5555/original");
        assertThat(paper.getNormalizedArxivId()).isEqualTo("2601.01234");
        assertThat(paper.getProvider()).isEqualTo("semantic_scholar");
        assertThat(paper.getPublicationYear()).isEqualTo(2026);
        assertThat(paper.getAuthors()).containsExactly("Ada Researcher");
        assertThat(paper.getVenue()).isEqualTo("Journal");
        assertThat(paper.getAbstractText()).isEqualTo("Abstract");
        assertThat(paper.getMetadataSnapshot().get("doi")).isEqualTo("10.5555/original");
    }

    @Test
    void extractsOnlyExplicitEmbeddedUploadMetadata() throws Exception {
        PaperInput input =
                finalizeUpload(
                        pdf("Embedded metadata paper", "Machine readable paper"),
                        "filename fallback");

        assertThat(input.title()).isEqualTo("Embedded metadata paper");
        assertThat(input.doi()).isEqualTo("10.5555/embedded");
        assertThat(input.arxivId()).isEqualTo("2601.01234");
        assertThat(input.publicationYear()).isEqualTo(2026);
        assertThat(input.authors()).containsExactly("Ada Researcher", "Grace Scientist");
        assertThat(input.venue()).isEqualTo("Embedded Systems Journal");
        assertThat(input.abstractText()).isEqualTo("An embedded abstract.");
    }

    @Test
    void extractsTitleFromFirstPageLayoutInsteadOfContentStreamOrder() throws Exception {
        PaperInput input = finalizeUpload(layoutPdf(), "GRAG");

        assertThat(input.title()).isEqualTo("GRAG: Graph Retrieval-Augmented Generation");
    }

    @Test
    void usesFilenameWhenFirstPageLayoutHasNoConfidentTitle() throws Exception {
        PaperInput input = finalizeUpload(pdf(null, "Ordinary machine readable body text"), "GRAG");

        assertThat(input.title()).isEqualTo("GRAG");
    }

    private static PaperInput finalizeUpload(byte[] pdf, String fallbackTitle) throws Exception {
        UUID projectId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        var projects = mock(ProjectService.class);
        var project = mock(ProjectService.ProjectView.class);
        var membership = mock(ProjectService.MembershipView.class);
        when(project.status()).thenReturn(ProjectStatus.ACTIVE);
        when(project.currentMembership()).thenReturn(membership);
        when(membership.effectivePermissions()).thenReturn(List.of("PAPER_INGEST"));
        when(projects.getProject(actorId, projectId)).thenReturn(project);
        var identities = mock(IdentityDirectoryService.class);
        when(identities.isActive(actorId)).thenReturn(true);
        var committed = new AtomicReference<PaperCommitService.PreparedPaper>();
        var commit = mock(PaperCommitService.class);
        when(commit.commit(any(), any()))
                .thenAnswer(
                        invocation -> {
                            var prepared =
                                    (PaperCommitService.PreparedPaper) invocation.getArgument(0);
                            committed.set(prepared);
                            return new CommitResult(prepared.paperId(), "CREATED");
                        });
        Map<String, byte[]> objects = new HashMap<>();
        var storage = mock(PaperStoragePort.class);
        doAnswer(
                        invocation -> {
                            objects.put(
                                    invocation.getArgument(0),
                                    ((java.io.InputStream) invocation.getArgument(1))
                                            .readAllBytes());
                            return null;
                        })
                .when(storage)
                .write(anyString(), any(), anyLong(), anyString());
        when(storage.read(anyString()))
                .thenAnswer(
                        invocation ->
                                new ByteArrayInputStream(objects.get(invocation.getArgument(0))));
        doAnswer(
                        invocation -> {
                            objects.remove(invocation.getArgument(0));
                            return null;
                        })
                .when(storage)
                .delete(anyString());
        var service = new PaperFinalizationServiceImpl(projects, identities, commit, storage);

        service.finalizePaperWithOutcome(
                new PaperInput(
                        projectId,
                        actorId,
                        fallbackTitle,
                        null,
                        null,
                        null,
                        null,
                        "UPLOAD_PDF",
                        "upload:test",
                        "UPLOAD",
                        "UPLOAD",
                        "DOWNLOAD_ALLOWED",
                        "PROJECT_UPLOAD",
                        null,
                        "metadata-test"),
                new ByteArrayInputStream(pdf));

        return committed.get().input();
    }

    private static byte[] pdf(String embeddedTitle, String text) throws Exception {
        try (var document = new PDDocument();
                var output = new ByteArrayOutputStream()) {
            var info = document.getDocumentInformation();
            if (embeddedTitle != null) info.setTitle(embeddedTitle);
            info.setAuthor("Ada Researcher; Grace Scientist");
            info.setCustomMetadataValue("DOI", "https://doi.org/10.5555/embedded");
            info.setCustomMetadataValue("arXiv", "arXiv:2601.01234");
            info.setCustomMetadataValue("PublicationYear", "2026");
            info.setCustomMetadataValue("Venue", "Embedded Systems Journal");
            info.setCustomMetadataValue("Abstract", "An embedded abstract.");
            var page = new PDPage();
            document.addPage(page);
            try (var content = new PDPageContentStream(document, page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                content.newLineAtOffset(50, 700);
                content.showText(text);
                content.endText();
            }
            document.save(output);
            return output.toByteArray();
        }
    }

    private static byte[] layoutPdf() throws Exception {
        try (var document = new PDDocument();
                var output = new ByteArrayOutputStream()) {
            var page = new PDPage();
            document.addPage(page);
            try (var content = new PDPageContentStream(document, page)) {
                writeLine(
                        content,
                        "Findings of the Association for Computational Linguistics",
                        8,
                        100,
                        40);
                writeLine(
                        content,
                        "This ordinary body paragraph provides machine readable content",
                        10,
                        70,
                        540);
                writeLine(content, "GRAG: Graph Retrieval-Augmented Generation", 18, 100, 700);
            }
            document.save(output);
            return output.toByteArray();
        }
    }

    private static void writeLine(
            PDPageContentStream content, String text, float fontSize, float x, float y)
            throws Exception {
        content.beginText();
        content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), fontSize);
        content.newLineAtOffset(x, y);
        content.showText(text);
        content.endText();
    }
}
