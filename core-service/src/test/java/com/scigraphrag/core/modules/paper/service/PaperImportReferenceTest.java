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
}
