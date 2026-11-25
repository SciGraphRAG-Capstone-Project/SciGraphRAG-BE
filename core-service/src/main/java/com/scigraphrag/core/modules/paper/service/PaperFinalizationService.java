package com.scigraphrag.core.modules.paper.service;

import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;

/** Internal PAPER-101 boundary; public ingestion adapters belong to PAPER-102. */
public interface PaperFinalizationService {
    UUID finalizePaper(PaperInput input, InputStream content) throws IOException;

    UUID finalizePaper(PaperInput input, InputStream content, PaperIngestionCheckpoint checkpoint)
            throws IOException;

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
            Integer publicationYear) {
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
                    publicationYear);
        }
    }
}
