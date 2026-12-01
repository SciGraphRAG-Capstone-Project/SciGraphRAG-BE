package com.scigraphrag.core.modules.paper.service;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public interface PaperLibraryService {
    Page list(UUID actorId, UUID projectId, int page, int size, Filter filter);

    record Filter(
            String query,
            Integer publicationYear,
            String source,
            String status,
            Boolean hasWarning,
            String sortBy,
            String sortDirection) {}

    Paper get(UUID actorId, UUID projectId, UUID paperId);

    Paper unlink(UUID actorId, UUID projectId, UUID paperId);

    byte[] content(UUID actorId, UUID projectId, UUID paperId, boolean download);

    record ContentSource(
            String objectKey,
            long sizeBytes,
            String sha256,
            String method,
            String accessLevel,
            String rightsBasis,
            String attestationReference,
            String fullTextSource,
            String sourceVersion,
            String licenseId,
            String licenseUrl,
            String arxivId) {}

    record Paper(
            UUID id,
            UUID projectId,
            String sourceType,
            String externalSource,
            String externalId,
            String doi,
            String arxivId,
            String title,
            String contentSha256,
            List<String> authors,
            Integer publicationYear,
            String venue,
            @JsonProperty("abstract") String abstractText,
            boolean sourceAvailable,
            Instant createdAt) {}

    record Provenance(
            String ingestionMethod,
            String metadataSource,
            String fullTextSource,
            String sourceVersion,
            Instant retrievedAt,
            String sha256,
            String accessLevel,
            String rightsBasis,
            String licenseId,
            String licenseUrl,
            String providerPolicyVersion,
            Instant termsCheckedAt,
            Map<String, Object> metadataSnapshot,
            Map<String, Object> validationSummary,
            UUID ingestionRunId) {}

    record Entry(
            Paper paper, String status, boolean linked, Provenance provenance, Instant addedAt) {}

    record PageMetadata(
            int page, int size, long totalElements, int totalPages, boolean first, boolean last) {}

    record Page(List<Entry> items, PageMetadata page) {}
}
