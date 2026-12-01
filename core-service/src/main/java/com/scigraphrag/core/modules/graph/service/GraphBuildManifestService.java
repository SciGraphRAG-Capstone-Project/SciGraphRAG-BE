package com.scigraphrag.core.modules.graph.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.graph.service.impl.GraphBuildCandidateJpaRepository.OntologySnapshot;
import com.scigraphrag.core.modules.paper.service.port.PaperStoragePort;
import java.io.ByteArrayInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** Writes the fixed build input outside the database transaction. */
@Service
@RequiredArgsConstructor
public class GraphBuildManifestService {
    private final ObjectMapper mapper;
    private final PaperStoragePort storage;

    public Manifest write(
            UUID projectId,
            UUID buildId,
            UUID requesterMemberId,
            UUID ontologyReleaseId,
            OntologySnapshot ontology,
            String pipelineConfigId,
            Map<String, String> pinnedScientificConfig,
            List<GraphBuildInputService.SourceInput> selected) {
        if (projectId == null
                || buildId == null
                || requesterMemberId == null
                || ontologyReleaseId == null
                || ontology == null
                || ontology.domainPath() == null
                || ontology.domainPath().isEmpty()
                || ontology.entityTypes() == null
                || ontology.relationTypes() == null
                || pipelineConfigId == null
                || pipelineConfigId.isBlank()
                || pinnedScientificConfig == null
                || pinnedScientificConfig.isEmpty()
                || selected == null
                || selected.isEmpty()
                || selected.stream().anyMatch(java.util.Objects::isNull)
                || pinnedScientificConfig.keySet().stream().anyMatch(k -> k == null || k.isBlank())
                || pinnedScientificConfig.values().stream().anyMatch(v -> v == null || v.isBlank())
                || (selected != null
                        && selected.stream()
                                .filter(java.util.Objects::nonNull)
                                .anyMatch(
                                        p ->
                                                p.processing() == null
                                                        || p.processing().runId() == null
                                                        || p.processing().parseObjectKey() == null
                                                        || p.processing().chunkObjectKey()
                                                                == null))) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.BUILD_NOT_READY,
                    "Build input lacks approved configuration or processing artifacts");
        }
        try {
            if (selected.stream()
                            .map(GraphBuildInputService.SourceInput::paperId)
                            .distinct()
                            .count()
                    != selected.size()) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        ErrorCode.BUILD_NOT_READY,
                        "Build manifest contains duplicate Papers");
            }
            // Map ordering and sorted Paper IDs make retries reproducible across JVM instances.
            List<GraphBuildInputService.SourceInput> papers =
                    selected.stream()
                            .sorted(
                                    java.util.Comparator.comparing(
                                            GraphBuildInputService.SourceInput::paperId))
                            .toList();
            Map<String, Object> fields = new java.util.TreeMap<>();
            fields.put("schemaVersion", 1);
            fields.put("projectId", projectId);
            fields.put("buildId", buildId);
            fields.put("requestedByMemberId", requesterMemberId);
            fields.put("ontologyReleaseId", ontologyReleaseId);
            fields.put("ontology", ontology);
            fields.put("pipelineConfigId", pipelineConfigId);
            fields.put("scientificConfig", new java.util.TreeMap<>(pinnedScientificConfig));
            fields.put("papers", papers);
            byte[] bytes = mapper.writeValueAsBytes(fields);
            String key = "projects/" + projectId + "/builds/" + buildId + "/input-manifest.json";
            storage.write(key, new ByteArrayInputStream(bytes), bytes.length, "application/json");
            return new Manifest(key, sha256(bytes), bytes.length);
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw new IllegalStateException("Build manifest serialization failed", ex);
        }
    }

    public record Manifest(String objectKey, String sha256, int sizeBytes) {}

    public void delete(Manifest manifest) {
        if (manifest != null) storage.delete(manifest.objectKey());
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
