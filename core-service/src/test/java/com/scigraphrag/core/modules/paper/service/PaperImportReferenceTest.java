package com.scigraphrag.core.modules.paper.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scigraphrag.core.modules.paper.enums.PaperIngestionMethod;
import org.junit.jupiter.api.Test;

class PaperImportReferenceTest {
    @Test
    void normalizesStrongIdentifiersWithoutChoosingAnotherSource() {
        assertThat(
                        new PaperImportReference(
                                        PaperIngestionMethod.DOI, "HTTPS://doi.org/10.1234/ABC")
                                .reference())
                .isEqualTo("10.1234/abc");
        assertThat(
                        new PaperImportReference(
                                        PaperIngestionMethod.ARXIV_ID, "arXiv:2401.12345v2")
                                .reference())
                .isEqualTo("2401.12345v2");
    }

    @Test
    void rejectsMalformedReferencesAndUnsupportedUploadImport() {
        assertThatThrownBy(() -> new PaperImportReference(PaperIngestionMethod.DOI, "not-a-doi"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () -> new PaperImportReference(PaperIngestionMethod.ARXIV_ID, "../../etc"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PaperImportReference(PaperIngestionMethod.UPLOAD_PDF, "any"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsMissingMethodAndInvalidReferenceLength() {
        assertThatThrownBy(() -> new PaperImportReference(null, "10.1234/paper"))
                .isInstanceOf(IllegalArgumentException.class);
        for (String reference : new String[] {null, "  ", "x".repeat(2001)}) {
            assertThatThrownBy(() -> new PaperImportReference(PaperIngestionMethod.DOI, reference))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void validatesSearchCandidateAndArxivUrl() {
        assertThat(
                        new PaperImportReference(PaperIngestionMethod.SEARCH_CANDIDATE, "  id-7  ")
                                .reference())
                .isEqualTo("id-7");
        assertThatThrownBy(
                        () ->
                                new PaperImportReference(
                                        PaperIngestionMethod.SEARCH_CANDIDATE, "x".repeat(256)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(
                        new PaperImportReference(
                                        PaperIngestionMethod.ARXIV_ID,
                                        "https://arxiv.org/abs/2401.12345v2")
                                .reference())
                .isEqualTo("2401.12345v2");
    }
}
