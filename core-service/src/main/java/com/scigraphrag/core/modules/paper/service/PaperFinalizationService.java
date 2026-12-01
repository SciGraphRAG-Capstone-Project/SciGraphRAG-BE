package com.scigraphrag.core.modules.paper.service;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.UUID;

/** Internal PAPER-101 boundary; public ingestion adapters belong to PAPER-102. */
public interface PaperFinalizationService {
    UUID finalizePaper(PaperInput input, InputStream content) throws IOException;

    UUID finalizePaper(PaperInput input, InputStream content, PaperIngestionCheckpoint checkpoint)
            throws IOException;

    FinalizationResult finalizePaperWithOutcome(PaperInput input, InputStream content)
            throws IOException;

    FinalizationResult finalizePaperWithOutcome(
            PaperInput input, InputStream content, PaperIngestionCheckpoint checkpoint)
            throws IOException;

    record FinalizationResult(UUID paperId, String outcome) {}

    record PaperInput(
            UUID projectId,
            UUID actorUserId,
            String title,
            String doi,
            String arxivId,
            String provider,
            String providerId,
            String method,
            String sourceReference,
            String metadataSource,
            String fullTextSource,
            String accessLevel,
            String rightsBasis,
            String attestationReference,
            String idempotencyKey,
            String sourceVersion,
            String licenseId,
            String licenseUrl,
            String providerPolicyVersion,
            Integer publicationYear,
            List<String> authors,
            String venue,
            String abstractText) {
        public PaperInput(
                UUID projectId,
                UUID actorUserId,
                String title,
                String doi,
                String arxivId,
                String provider,
                String providerId,
                String method,
                String sourceReference,
                String metadataSource,
                String fullTextSource,
                String accessLevel,
                String rightsBasis,
                String attestationReference,
                String idempotencyKey,
                String sourceVersion,
                String licenseId,
                String licenseUrl,
                String providerPolicyVersion) {
            this(
                    projectId,
                    actorUserId,
                    title,
                    doi,
                    arxivId,
                    provider,
                    providerId,
                    method,
                    sourceReference,
                    metadataSource,
                    fullTextSource,
                    accessLevel,
                    rightsBasis,
                    attestationReference,
                    idempotencyKey,
                    sourceVersion,
                    licenseId,
                    licenseUrl,
                    providerPolicyVersion,
                    null,
                    null,
                    null,
                    null);
        }

        public PaperInput(
                UUID projectId,
                UUID actorUserId,
                String title,
                String doi,
                String arxivId,
                String provider,
                String providerId,
                String method,
                String sourceReference,
                String metadataSource,
                String fullTextSource,
                String accessLevel,
                String rightsBasis,
                String attestationReference,
                String idempotencyKey,
                String sourceVersion,
                String licenseId,
                String licenseUrl,
                String providerPolicyVersion,
                Integer publicationYear) {
            this(
                    projectId,
                    actorUserId,
                    title,
                    doi,
                    arxivId,
                    provider,
                    providerId,
                    method,
                    sourceReference,
                    metadataSource,
                    fullTextSource,
                    accessLevel,
                    rightsBasis,
                    attestationReference,
                    idempotencyKey,
                    sourceVersion,
                    licenseId,
                    licenseUrl,
                    providerPolicyVersion,
                    publicationYear,
                    null,
                    null,
                    null);
        }

        public PaperInput(
                UUID projectId,
                UUID actorUserId,
                String title,
                String doi,
                String arxivId,
                String provider,
                String providerId,
                String method,
                String sourceReference,
                String metadataSource,
                String fullTextSource,
                String accessLevel,
                String rightsBasis,
                String attestationReference,
                String idempotencyKey) {
            this(
                    projectId,
                    actorUserId,
                    title,
                    doi,
                    arxivId,
                    provider,
                    providerId,
                    method,
                    sourceReference,
                    metadataSource,
                    fullTextSource,
                    accessLevel,
                    rightsBasis,
                    attestationReference,
                    idempotencyKey,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null);
        }

        public PaperInput withTitle(String canonicalTitle) {
            return new PaperInput(
                    projectId,
                    actorUserId,
                    canonicalTitle,
                    doi,
                    arxivId,
                    provider,
                    providerId,
                    method,
                    sourceReference,
                    metadataSource,
                    fullTextSource,
                    accessLevel,
                    rightsBasis,
                    attestationReference,
                    idempotencyKey,
                    sourceVersion,
                    licenseId,
                    licenseUrl,
                    providerPolicyVersion,
                    publicationYear,
                    authors,
                    venue,
                    abstractText);
        }

        public PaperInput withUploadMetadata(
                String canonicalTitle,
                String embeddedDoi,
                String embeddedArxivId,
                Integer embeddedPublicationYear,
                List<String> embeddedAuthors,
                String embeddedVenue,
                String embeddedAbstract) {
            return new PaperInput(
                    projectId,
                    actorUserId,
                    canonicalTitle,
                    embeddedDoi == null ? doi : embeddedDoi,
                    embeddedArxivId == null ? arxivId : embeddedArxivId,
                    provider,
                    providerId,
                    method,
                    sourceReference,
                    metadataSource,
                    fullTextSource,
                    accessLevel,
                    rightsBasis,
                    attestationReference,
                    idempotencyKey,
                    sourceVersion,
                    licenseId,
                    licenseUrl,
                    providerPolicyVersion,
                    embeddedPublicationYear == null ? publicationYear : embeddedPublicationYear,
                    embeddedAuthors == null ? authors : embeddedAuthors,
                    embeddedVenue == null ? venue : embeddedVenue,
                    embeddedAbstract == null ? abstractText : embeddedAbstract);
        }
    }
}
