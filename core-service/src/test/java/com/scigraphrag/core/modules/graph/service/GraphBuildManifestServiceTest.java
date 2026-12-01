package com.scigraphrag.core.modules.graph.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.graph.service.impl.GraphBuildCandidateJpaRepository.OntologySnapshot;
import com.scigraphrag.core.modules.graph.service.impl.GraphBuildCandidateJpaRepository.OntologyTerm;
import com.scigraphrag.core.modules.paper.service.port.PaperStoragePort;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class GraphBuildManifestServiceTest {
    private final PaperStoragePort storage = mock(PaperStoragePort.class);
    private final GraphBuildManifestService service =
            new GraphBuildManifestService(new ObjectMapper(), storage);
    private final UUID projectId = UUID.randomUUID();
    private final UUID buildId = UUID.randomUUID();
    private final UUID memberId = UUID.randomUUID();
    private final UUID ontologyId = UUID.randomUUID();
    private final OntologySnapshot ontology =
            new OntologySnapshot(
                    "v1",
                    List.of(new OntologyTerm("CS", "Computer Science", null)),
                    List.of(new OntologyTerm("METHOD", "Method", null)),
                    List.of(new OntologyTerm("USES", "Uses", null)));
    private final UUID paperId = UUID.randomUUID();

    @Test
    void pinsExactSourceAndProcessingArtifactsWithStoredHash() throws Exception {
        var run =
                new GraphProcessingInputRepository.ProcessingInput(
                        UUID.randomUUID(),
                        "parse-config-v1",
                        "parse.json",
                        "b".repeat(64),
                        "chunks.json",
                        "c".repeat(64));
        var source =
                new GraphBuildInputService.SourceInput(
                        UUID.randomUUID(),
                        paperId,
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "source.pdf",
                        "a".repeat(64),
                        run);
        var manifest =
                service.write(
                        projectId,
                        buildId,
                        memberId,
                        ontologyId,
                        ontology,
                        "pipeline-v1",
                        Map.of("embeddingRevision", "pinned-revision"),
                        List.of(source));

        ArgumentCaptor<InputStream> content = ArgumentCaptor.forClass(InputStream.class);
        verify(storage)
                .write(
                        eq(manifest.objectKey()),
                        content.capture(),
                        eq((long) manifest.sizeBytes()),
                        eq("application/json"));
        byte[] bytes = content.getValue().readAllBytes();
        var json = new ObjectMapper().readTree(bytes);
        assertThat(manifest.objectKey())
                .isEqualTo("projects/" + projectId + "/builds/" + buildId + "/input-manifest.json");
        assertThat(json.required("papers").get(0).required("paperId").asText())
                .isEqualTo(paperId.toString());
        assertThat(json.required("papers").get(0).required("processing").required("runId").asText())
                .isEqualTo(run.runId().toString());
        assertThat(
                        json.required("ontology")
                                .required("domainPath")
                                .get(0)
                                .required("code")
                                .asText())
                .isEqualTo("CS");
        assertThat(
                        json.required("ontology")
                                .required("entityTypes")
                                .get(0)
                                .required("code")
                                .asText())
                .isEqualTo("METHOD");
        assertThat(manifest.sha256())
                .isEqualTo(
                        java.util.HexFormat.of()
                                .formatHex(
                                        java.security.MessageDigest.getInstance("SHA-256")
                                                .digest(bytes)));
    }

    @Test
    void missingPinnedConfigurationNeverWritesManifest() {
        assertThatThrownBy(
                        () ->
                                service.write(
                                        projectId,
                                        buildId,
                                        memberId,
                                        ontologyId,
                                        ontology,
                                        "pipeline-v1",
                                        Map.of(),
                                        List.of(mock(GraphBuildInputService.SourceInput.class))))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(storage);
    }

    @Test
    void missingProcessingLineageNeverWritesManifest() {
        var source =
                new GraphBuildInputService.SourceInput(
                        UUID.randomUUID(),
                        paperId,
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "source.pdf",
                        "a".repeat(64),
                        null);
        assertThatThrownBy(
                        () ->
                                service.write(
                                        projectId,
                                        buildId,
                                        memberId,
                                        ontologyId,
                                        ontology,
                                        "pipeline-v1",
                                        Map.of("embeddingRevision", "pinned-revision"),
                                        List.of(source)))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(storage);
    }

    @Test
    void missingIdentityOrSelectionCannotCreateArtifact() {
        var processed =
                new GraphProcessingInputRepository.ProcessingInput(
                        UUID.randomUUID(),
                        "parse-v1",
                        "parse.json",
                        "b".repeat(64),
                        "chunks.json",
                        "c".repeat(64));
        var source =
                new GraphBuildInputService.SourceInput(
                        UUID.randomUUID(),
                        paperId,
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "source.pdf",
                        "a".repeat(64),
                        processed);
        var pins = Map.of("embeddingRevision", "pinned-revision");
        assertThatThrownBy(
                        () ->
                                service.write(
                                        null,
                                        buildId,
                                        memberId,
                                        ontologyId,
                                        ontology,
                                        "pipeline-v1",
                                        pins,
                                        List.of(source)))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(
                        () ->
                                service.write(
                                        projectId,
                                        null,
                                        memberId,
                                        ontologyId,
                                        ontology,
                                        "pipeline-v1",
                                        pins,
                                        List.of(source)))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(
                        () ->
                                service.write(
                                        projectId,
                                        buildId,
                                        null,
                                        ontologyId,
                                        ontology,
                                        "pipeline-v1",
                                        pins,
                                        List.of(source)))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(
                        () ->
                                service.write(
                                        projectId,
                                        buildId,
                                        memberId,
                                        null,
                                        ontology,
                                        "pipeline-v1",
                                        pins,
                                        List.of(source)))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(
                        () ->
                                service.write(
                                        projectId,
                                        buildId,
                                        memberId,
                                        ontologyId,
                                        ontology,
                                        null,
                                        pins,
                                        List.of(source)))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(
                        () ->
                                service.write(
                                        projectId,
                                        buildId,
                                        memberId,
                                        ontologyId,
                                        ontology,
                                        "pipeline-v1",
                                        pins,
                                        List.of()))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(
                        () ->
                                service.write(
                                        projectId,
                                        buildId,
                                        memberId,
                                        ontologyId,
                                        ontology,
                                        "pipeline-v1",
                                        pins,
                                        List.of(source, source)))
                .isInstanceOf(ApiException.class);
        verifyNoInteractions(storage);
    }
}
