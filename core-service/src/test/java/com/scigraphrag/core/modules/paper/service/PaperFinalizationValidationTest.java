package com.scigraphrag.core.modules.paper.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import com.scigraphrag.core.modules.paper.service.PaperFinalizationService.PaperInput;
import com.scigraphrag.core.modules.paper.service.impl.PaperFinalizationServiceImpl;
import com.scigraphrag.core.modules.paper.service.port.PaperStoragePort;
import com.scigraphrag.core.modules.project.service.ProjectService;
import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PaperFinalizationValidationTest {
    private final ProjectService projects = mock(ProjectService.class);
    private final IdentityDirectoryService identities = mock(IdentityDirectoryService.class);
    private final PaperCommitService commit = mock(PaperCommitService.class);
    private final PaperStoragePort storage = mock(PaperStoragePort.class);
    private final PaperFinalizationService service =
            new PaperFinalizationServiceImpl(projects, identities, commit, storage);
    private final UUID project = UUID.randomUUID();
    private final UUID actor = UUID.randomUUID();

    @Test
    void rejectsIncompleteUploadIdentityAndRightsBeforeStorage() {
        List<PaperInput> invalid =
                List.of(
                        upload(
                                null,
                                actor,
                                "UPLOAD_PDF",
                                "upload",
                                "key",
                                "ATTESTATION",
                                "PREVIEW_ONLY",
                                "UPLOAD",
                                "UPLOAD",
                                "v1"),
                        upload(
                                project,
                                null,
                                "UPLOAD_PDF",
                                "upload",
                                "key",
                                "ATTESTATION",
                                "PREVIEW_ONLY",
                                "UPLOAD",
                                "UPLOAD",
                                "v1"),
                        upload(
                                project,
                                actor,
                                null,
                                "upload",
                                "key",
                                "ATTESTATION",
                                "PREVIEW_ONLY",
                                "UPLOAD",
                                "UPLOAD",
                                "v1"),
                        upload(
                                project,
                                actor,
                                "UPLOAD_PDF",
                                null,
                                "key",
                                "ATTESTATION",
                                "PREVIEW_ONLY",
                                "UPLOAD",
                                "UPLOAD",
                                "v1"),
                        upload(
                                project,
                                actor,
                                "UPLOAD_PDF",
                                "upload",
                                null,
                                "ATTESTATION",
                                "PREVIEW_ONLY",
                                "UPLOAD",
                                "UPLOAD",
                                "v1"),
                        upload(
                                project,
                                actor,
                                "UPLOAD_PDF",
                                "upload",
                                "key",
                                null,
                                "PREVIEW_ONLY",
                                "UPLOAD",
                                "UPLOAD",
                                "v1"),
                        upload(
                                project,
                                actor,
                                "UPLOAD_PDF",
                                "upload",
                                "key",
                                "ATTESTATION",
                                null,
                                "UPLOAD",
                                "UPLOAD",
                                "v1"),
                        upload(
                                project,
                                actor,
                                "UPLOAD_PDF",
                                "upload",
                                "key",
                                "ATTESTATION",
                                "PREVIEW_ONLY",
                                null,
                                "UPLOAD",
                                "v1"),
                        upload(
                                project,
                                actor,
                                "UPLOAD_PDF",
                                "upload",
                                "key",
                                "ATTESTATION",
                                "PREVIEW_ONLY",
                                "UPLOAD",
                                null,
                                "v1"),
                        upload(
                                project,
                                actor,
                                "UPLOAD_PDF",
                                "upload",
                                "key",
                                "ATTESTATION",
                                "PREVIEW_ONLY",
                                "UPLOAD",
                                "UPLOAD",
                                null));
        for (PaperInput input : invalid) {
            assertThatThrownBy(
                            () ->
                                    service.finalizePaper(
                                            input, new ByteArrayInputStream(new byte[] {1})))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(
                        () -> service.finalizePaper(null, new ByteArrayInputStream(new byte[] {1})))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(projects, identities, commit, storage);
    }

    @Test
    void rejectsImportWithoutCanonicalTitleBeforeStorage() {
        PaperInput input =
                upload(
                        project,
                        actor,
                        "ARXIV_ID",
                        "2401.00001",
                        "key",
                        "CC_BY",
                        "DOWNLOAD_ALLOWED",
                        "SEMANTIC_SCHOLAR",
                        "SEMANTIC_SCHOLAR",
                        null);
        assertThatThrownBy(
                        () ->
                                service.finalizePaper(
                                        input, new ByteArrayInputStream(new byte[] {1})))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("title");
        verifyNoInteractions(projects, identities, commit, storage);
    }

    private static PaperInput upload(
            UUID project,
            UUID actor,
            String method,
            String sourceReference,
            String key,
            String rights,
            String access,
            String metadata,
            String fullText,
            String attestation) {
        return new PaperInput(
                project,
                actor,
                null,
                null,
                null,
                null,
                null,
                method,
                sourceReference,
                metadata,
                fullText,
                access,
                rights,
                attestation,
                key);
    }
}
