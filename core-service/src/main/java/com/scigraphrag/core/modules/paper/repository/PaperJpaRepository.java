package com.scigraphrag.core.modules.paper.repository;

import com.scigraphrag.core.modules.paper.entity.PaperEntity;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PaperJpaRepository extends JpaRepository<PaperEntity, UUID> {
    @Query(
            """
            select paper from PaperEntity paper where paper.projectId = :projectId
              and (paper.normalizedDoi = :doi or paper.normalizedArxivId = :arxiv
                   or (paper.provider = :provider and paper.normalizedProviderId = :providerId)
                   or (paper.canonicalTitle = :title and paper.contentSha256 = :hash))
            """)
    List<PaperEntity> findDedupCandidates(
            @Param("projectId") UUID projectId,
            @Param("doi") String doi,
            @Param("arxiv") String arxiv,
            @Param("provider") String provider,
            @Param("providerId") String providerId,
            @Param("title") String title,
            @Param("hash") String hash);

    @Query(
            value =
                    "SELECT paper_id, request_hash FROM paper_ingestion_runs WHERE project_id = :projectId AND idempotency_key = :key",
            nativeQuery = true)
    List<Object[]> findPriorRun(@Param("projectId") UUID projectId, @Param("key") String key);

    @Query(
            value =
                    "SELECT id FROM paper_ingestion_runs WHERE project_id = :projectId AND idempotency_key = :key",
            nativeQuery = true)
    UUID findRunId(@Param("projectId") UUID projectId, @Param("key") String key);

    @Query(
            value =
                    "SELECT final_object_key FROM paper_sources WHERE project_id = :projectId AND paper_id = :paperId ORDER BY created_at, id LIMIT 1",
            nativeQuery = true)
    String findExistingSourceKey(
            @Param("projectId") UUID projectId, @Param("paperId") UUID paperId);

    @Query(
            value =
                    "SELECT EXISTS(SELECT 1 FROM project_papers WHERE project_id = :projectId AND paper_id = :paperId AND linked = true)",
            nativeQuery = true)
    boolean hasLinkedOccurrence(@Param("projectId") UUID projectId, @Param("paperId") UUID paperId);

    @Modifying
    @Query(
            value =
                    """
            INSERT INTO paper_ingestion_runs
              (id, project_id, paper_id, requested_by_member_id, method, source_reference,
               idempotency_key, request_hash, status, validation_summary, created_at, updated_at)
            VALUES (:id, :projectId, :paperId, :memberId, :method, :sourceReference,
                    :key, :requestHash, 'FINALIZED',
                    CAST('{"machineReadable":true,"checksumVerified":true}' AS jsonb), now(), now())
            """,
            nativeQuery = true)
    void insertRun(
            @Param("id") UUID id,
            @Param("projectId") UUID projectId,
            @Param("paperId") UUID paperId,
            @Param("memberId") UUID memberId,
            @Param("method") String method,
            @Param("sourceReference") String sourceReference,
            @Param("key") String key,
            @Param("requestHash") String requestHash);

    @Modifying
    @Query(
            value =
                    """
            INSERT INTO paper_sources
              (id, project_id, paper_id, ingestion_run_id, method, metadata_source,
               full_text_source, original_reference, retrieved_at, staging_object_key,
               final_object_key, mime_type, size_bytes, sha256, access_level, rights_basis,
               terms_checked_at, uploader_attestation_ref, source_version, license_id,
               license_url, provider_policy_version, validation_summary, created_at)
            VALUES (:id, :projectId, :paperId, :runId, :method, :metadataSource,
                    :fullTextSource, :sourceReference, now(), :staging, :finalKey,
                    'application/pdf', :size, :hash, :accessLevel, :rightsBasis, now(),
                    :attestation, :sourceVersion, :licenseId, :licenseUrl, :providerPolicyVersion,
                    CAST('{"machineReadable":true,"checksumVerified":true}' AS jsonb), now())
            """,
            nativeQuery = true)
    void insertSource(
            @Param("id") UUID id,
            @Param("projectId") UUID projectId,
            @Param("paperId") UUID paperId,
            @Param("runId") UUID runId,
            @Param("method") String method,
            @Param("metadataSource") String metadataSource,
            @Param("fullTextSource") String fullTextSource,
            @Param("sourceReference") String sourceReference,
            @Param("staging") String staging,
            @Param("finalKey") String finalKey,
            @Param("size") long size,
            @Param("hash") String hash,
            @Param("accessLevel") String accessLevel,
            @Param("rightsBasis") String rightsBasis,
            @Param("attestation") String attestation,
            @Param("sourceVersion") String sourceVersion,
            @Param("licenseId") String licenseId,
            @Param("licenseUrl") String licenseUrl,
            @Param("providerPolicyVersion") String providerPolicyVersion);

    @Modifying
    @Query(
            value =
                    """
            INSERT INTO project_papers
              (id, project_id, paper_id, source_id, selected_by_member_id, linked, status, created_at)
            VALUES (:id, :projectId, :paperId, :sourceId, :memberId, true, 'READY', now())
            """,
            nativeQuery = true)
    void insertLibraryOccurrence(
            @Param("id") UUID id,
            @Param("projectId") UUID projectId,
            @Param("paperId") UUID paperId,
            @Param("sourceId") UUID sourceId,
            @Param("memberId") UUID memberId);
}
