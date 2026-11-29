package com.scigraphrag.core.modules.paper.repository;

import com.scigraphrag.core.modules.paper.entity.PaperEntity;
import java.time.Instant;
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
            VALUES (:id, :projectId, :paperId, :sourceId, :memberId, true, 'VALIDATING', now())
            """,
            nativeQuery = true)
    void insertLibraryOccurrence(
            @Param("id") UUID id,
            @Param("projectId") UUID projectId,
            @Param("paperId") UUID paperId,
            @Param("sourceId") UUID sourceId,
            @Param("memberId") UUID memberId);

    interface BatchKeyRow {
        UUID getId();

        String getRequestHash();
    }

    interface BatchRow {
        UUID getId();

        UUID getProjectId();

        String getStatus();

        Instant getCreatedAt();

        Instant getCompletedAt();
    }

    interface BatchItemRow {
        UUID getId();

        String getMethod();

        String getReference();

        String getStatus();

        UUID getPaperId();

        String getOutcomeCode();

        String getMessage();

        Integer getPosition();

        Integer getClaimVersion();

        Instant getFinalizationStartedAt();
    }

    interface BatchClaimRow {
        UUID getProjectId();

        UUID getActorUserId();

        String getStatus();
    }

    interface BatchCheckpointRow {
        String getBatchStatus();

        String getItemStatus();

        Integer getClaimVersion();

        Instant getFinalizationStartedAt();
    }

    interface ObjectIntentRow {
        UUID getProjectId();

        Integer getClaimVersion();

        Integer getItemClaimVersion();

        String getItemStatus();

        String getStagingObjectKey();

        String getFinalObjectKey();
    }

    @Modifying
    @Query(
            value =
                    "INSERT INTO paper_ingestion_object_intents(id,project_id,batch_item_id,claim_version,staging_object_key,final_object_key,content_sha256,content_bytes) VALUES (:id,:projectId,:itemId,:version,:staging,:finalKey,:sha256,:size)",
            nativeQuery = true)
    void insertObjectIntent(
            @Param("id") UUID id,
            @Param("projectId") UUID projectId,
            @Param("itemId") UUID itemId,
            @Param("version") int version,
            @Param("staging") String staging,
            @Param("finalKey") String finalKey,
            @Param("sha256") String sha256,
            @Param("size") long size);

    @Query(
            value =
                    "SELECT o.id FROM paper_ingestion_object_intents o JOIN paper_ingestion_batch_items i ON i.id=o.batch_item_id WHERE o.next_cleanup_at<=now() AND (i.claim_version<>o.claim_version OR i.status IN ('READY','PARTIAL','FAILED','CANCELLED')) ORDER BY o.next_cleanup_at,o.id LIMIT 50",
            nativeQuery = true)
    List<UUID> cleanupObjectIntentIds();

    @Query(
            value =
                    "SELECT i.batch_id FROM paper_ingestion_object_intents o JOIN paper_ingestion_batch_items i ON i.id=o.batch_item_id WHERE o.id=:intentId",
            nativeQuery = true)
    UUID batchIdForObjectIntent(@Param("intentId") UUID intentId);

    @Query(
            value =
                    "SELECT o.project_id AS projectId,o.claim_version AS claimVersion,i.claim_version AS itemClaimVersion,i.status AS itemStatus,o.staging_object_key AS stagingObjectKey,o.final_object_key AS finalObjectKey FROM paper_ingestion_object_intents o JOIN paper_ingestion_batch_items i ON i.id=o.batch_item_id WHERE o.id=:intentId FOR UPDATE OF o",
            nativeQuery = true)
    ObjectIntentRow lockObjectIntent(@Param("intentId") UUID intentId);

    @Query(
            value =
                    "SELECT EXISTS(SELECT 1 FROM paper_sources WHERE project_id=:projectId AND final_object_key=:objectKey)",
            nativeQuery = true)
    boolean isFinalObjectReferenced(
            @Param("projectId") UUID projectId, @Param("objectKey") String objectKey);

    @Modifying
    @Query(
            value =
                    "UPDATE paper_ingestion_object_intents SET next_cleanup_at=now()+interval '1 minute' WHERE id=:intentId",
            nativeQuery = true)
    void deferObjectIntentCleanup(@Param("intentId") UUID intentId);

    @Query(
            value =
                    "SELECT id, request_hash AS requestHash FROM paper_ingestion_batches WHERE project_id=:projectId AND idempotency_key=:key",
            nativeQuery = true)
    BatchKeyRow findBatchByKey(@Param("projectId") UUID projectId, @Param("key") String key);

    @Modifying
    @Query(
            value =
                    "INSERT INTO paper_ingestion_batches(id,project_id,actor_user_id,idempotency_key,request_hash,status) VALUES (:id,:projectId,:actor,:key,:hash,'QUEUED')",
            nativeQuery = true)
    void insertBatch(
            @Param("id") UUID id,
            @Param("projectId") UUID projectId,
            @Param("actor") UUID actor,
            @Param("key") String key,
            @Param("hash") String hash);

    @Modifying
    @Query(
            value =
                    "INSERT INTO paper_ingestion_batch_items(id,project_id,batch_id,position,method,reference,status) VALUES (:id,:projectId,:batchId,:position,:method,:reference,'CANDIDATE')",
            nativeQuery = true)
    void insertBatchItem(
            @Param("id") UUID id,
            @Param("projectId") UUID projectId,
            @Param("batchId") UUID batchId,
            @Param("position") int position,
            @Param("method") String method,
            @Param("reference") String reference);

    @Query(
            value =
                    "SELECT id, project_id AS projectId, status, created_at AS createdAt, completed_at AS completedAt FROM paper_ingestion_batches WHERE project_id=:projectId AND id=:batchId",
            nativeQuery = true)
    BatchRow findBatch(@Param("projectId") UUID projectId, @Param("batchId") UUID batchId);

    @Query(
            value =
                    "SELECT id, method, reference, status, paper_id AS paperId, outcome_code AS outcomeCode, message, position FROM paper_ingestion_batch_items WHERE batch_id=:batchId ORDER BY position",
            nativeQuery = true)
    List<BatchItemRow> findBatchItems(@Param("batchId") UUID batchId);

    @Query(
            value =
                    "SELECT id FROM paper_ingestion_batches WHERE status IN ('QUEUED','RUNNING','CANCEL_REQUESTED') ORDER BY created_at,id",
            nativeQuery = true)
    List<UUID> activeBatchIds();

    @Query(
            value =
                    "SELECT project_id AS projectId,actor_user_id AS actorUserId,status FROM paper_ingestion_batches WHERE id=:batchId AND status IN ('QUEUED','RUNNING','CANCEL_REQUESTED') FOR UPDATE SKIP LOCKED",
            nativeQuery = true)
    BatchClaimRow lockActiveBatch(@Param("batchId") UUID batchId);

    @Query(
            value =
                    "SELECT count(*) FROM paper_ingestion_batch_items WHERE project_id=:projectId AND status='FETCHING' AND lease_until>now()",
            nativeQuery = true)
    long countRunningBatchItems(@Param("projectId") UUID projectId);

    @Query(
            value =
                    "SELECT id,method,reference,position,claim_version AS claimVersion,finalization_started_at AS finalizationStartedAt FROM paper_ingestion_batch_items WHERE batch_id=:batchId AND next_attempt_at<=now() AND (status='CANDIDATE' OR (status='FETCHING' AND lease_until<now())) AND (:cancelRequested=false OR finalization_started_at IS NOT NULL) ORDER BY position LIMIT 1 FOR UPDATE SKIP LOCKED",
            nativeQuery = true)
    BatchItemRow lockNextBatchItem(
            @Param("batchId") UUID batchId, @Param("cancelRequested") boolean cancelRequested);

    @Modifying
    @Query(
            value =
                    "UPDATE paper_ingestion_batch_items SET status='FETCHING',claim_version=claim_version+1,lease_until=now()+interval '5 minutes' WHERE id=:itemId",
            nativeQuery = true)
    void markBatchItemFetching(@Param("itemId") UUID itemId);

    @Modifying
    @Query(
            value =
                    "UPDATE paper_ingestion_batches SET status='RUNNING' WHERE id=:batchId AND status='QUEUED'",
            nativeQuery = true)
    void markBatchRunning(@Param("batchId") UUID batchId);

    @Modifying
    @Query(
            value =
                    "UPDATE paper_ingestion_batch_items SET lease_until=now()+interval '5 minutes' WHERE id=:itemId AND claim_version=:version AND status='FETCHING'",
            nativeQuery = true)
    int renewBatchItemLease(@Param("itemId") UUID itemId, @Param("version") int version);

    @Query(
            value =
                    "SELECT b.status AS batchStatus,i.status AS itemStatus,i.claim_version AS claimVersion,i.finalization_started_at AS finalizationStartedAt FROM paper_ingestion_batch_items i JOIN paper_ingestion_batches b ON b.id=i.batch_id WHERE i.id=:itemId AND i.batch_id=:batchId",
            nativeQuery = true)
    BatchCheckpointRow batchCheckpoint(
            @Param("batchId") UUID batchId, @Param("itemId") UUID itemId);

    @Modifying
    @Query(
            value =
                    "UPDATE paper_ingestion_batch_items SET finalization_started_at=now() WHERE id=:itemId AND claim_version=:version AND status='FETCHING' AND finalization_started_at IS NULL",
            nativeQuery = true)
    int markBatchFinalizationStarted(@Param("itemId") UUID itemId, @Param("version") int version);

    @Modifying
    @Query(
            value =
                    "UPDATE paper_ingestion_batches SET status='CANCEL_REQUESTED' WHERE id=:batchId AND status IN ('QUEUED','RUNNING')",
            nativeQuery = true)
    int requestBatchCancellation(@Param("batchId") UUID batchId);

    @Modifying
    @Query(
            value =
                    "UPDATE paper_ingestion_batch_items SET status='CANCELLED',outcome_code='CANCELLED',message='Paper ingestion cancelled' WHERE batch_id=:batchId AND status='CANDIDATE'",
            nativeQuery = true)
    int cancelQueuedBatchItems(@Param("batchId") UUID batchId);

    @Modifying
    @Query(
            value =
                    "UPDATE paper_ingestion_batch_items SET status='CANCELLED',lease_until=NULL,outcome_code='CANCELLED',message='Paper ingestion cancelled' WHERE batch_id=:batchId AND status='FETCHING' AND finalization_started_at IS NULL AND lease_until<now()",
            nativeQuery = true)
    int cancelExpiredBatchItems(@Param("batchId") UUID batchId);

    @Query(
            value =
                    "SELECT count(*) FROM paper_ingestion_batch_items WHERE batch_id=:batchId AND status='CANCELLED'",
            nativeQuery = true)
    long countCancelledBatchItems(@Param("batchId") UUID batchId);

    @Query(
            value =
                    "SELECT paper_id FROM paper_ingestion_runs WHERE project_id=:projectId AND idempotency_key=:key",
            nativeQuery = true)
    UUID paperIdForBatchItem(@Param("projectId") UUID projectId, @Param("key") String key);

    @Query(
            value = "SELECT id FROM paper_ingestion_batches WHERE id=:batchId FOR UPDATE",
            nativeQuery = true)
    UUID lockBatchForFinish(@Param("batchId") UUID batchId);

    @Modifying
    @Query(
            value =
                    "UPDATE paper_ingestion_batch_items SET status=:status,paper_id=:paperId,outcome_code=:outcomeCode,message=:message,lease_until=NULL WHERE id=:itemId AND status='FETCHING' AND claim_version=:version",
            nativeQuery = true)
    int finishBatchItem(
            @Param("itemId") UUID itemId,
            @Param("version") int version,
            @Param("status") String status,
            @Param("paperId") UUID paperId,
            @Param("outcomeCode") String outcomeCode,
            @Param("message") String message);

    @Modifying
    @Query(
            value =
                    "UPDATE paper_ingestion_batch_items SET status='CANDIDATE',lease_until=NULL,next_attempt_at=now() + (:delaySeconds * interval '1 second'),outcome_code=:outcomeCode WHERE id=:itemId AND status='FETCHING' AND claim_version=:version",
            nativeQuery = true)
    int retryBatchItem(
            @Param("itemId") UUID itemId,
            @Param("version") int version,
            @Param("delaySeconds") int delaySeconds,
            @Param("outcomeCode") String outcomeCode);

    @Query(
            value =
                    "SELECT count(*) FROM paper_ingestion_batch_items WHERE batch_id=:batchId AND status IN ('CANDIDATE','FETCHING','STAGED','VALIDATING')",
            nativeQuery = true)
    long countPendingBatchItems(@Param("batchId") UUID batchId);

    @Query(
            value =
                    "SELECT count(*) FROM paper_ingestion_batch_items WHERE batch_id=:batchId AND status='READY'",
            nativeQuery = true)
    long countReadyBatchItems(@Param("batchId") UUID batchId);

    @Query(
            value =
                    "SELECT count(*) FROM paper_ingestion_batch_items WHERE batch_id=:batchId AND status='FAILED'",
            nativeQuery = true)
    long countFailedBatchItems(@Param("batchId") UUID batchId);

    @Modifying
    @Query(
            value =
                    "UPDATE paper_ingestion_batches SET status=:status,completed_at=now() WHERE id=:batchId",
            nativeQuery = true)
    void completeBatch(@Param("batchId") UUID batchId, @Param("status") String status);
}
