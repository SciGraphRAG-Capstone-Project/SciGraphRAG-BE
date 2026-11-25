package com.scigraphrag.core.modules.paper.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

import com.scigraphrag.core.modules.paper.dto.request.PaperImportRequest;
import com.scigraphrag.core.modules.paper.dto.request.PaperImportRequest.ImportMethod;
import com.scigraphrag.core.modules.paper.exception.PaperBatchCancelledException;
import com.scigraphrag.core.modules.paper.repository.PaperJpaRepository;
import com.scigraphrag.core.modules.paper.service.port.PaperStoragePort;
import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(properties = "core.paper.batch-poll-interval-ms=3600000")
@ActiveProfiles("test")
class PaperBatchJpaRepositoryIT {
    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:17.11-alpine3.24");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private PaperJpaRepository papers;
    @Autowired private PaperBatchService service;
    @Autowired private TransactionTemplate transactions;

    @Test
    void limitsOneActiveBatchAndFourRunningItemsWithIndependentOutcomes() {
        UUID actor = UUID.randomUUID();
        UUID project = seedProject(actor);
        UUID batch = UUID.randomUUID();
        var items =
                Collections.nCopies(5, new PaperImportRequest(ImportMethod.DOI, "10.1234/paper"));
        insertBatch(batch, project, actor, "batch-key-1", "0".repeat(64), items);
        assertThatThrownBy(
                        () ->
                                insertBatch(
                                        UUID.randomUUID(),
                                        project,
                                        actor,
                                        "batch-key-2",
                                        "1".repeat(64),
                                        items))
                .isInstanceOf(DataIntegrityViolationException.class);

        var claims =
                java.util.stream.IntStream.range(0, 4)
                        .mapToObj(i -> transactions.execute(status -> worker().claimOne(batch)))
                        .toList();
        assertThat(claims)
                .doesNotContainNull()
                .extracting(PaperBatchService.Work::position)
                .containsExactly(0, 1, 2, 3);
        PaperBatchService.Work blocked = transactions.execute(status -> worker().claimOne(batch));
        assertThat((Object) blocked).isNull();
        transactions.executeWithoutResult(
                status ->
                        worker().finish(
                                        claims.getFirst(),
                                        null,
                                        "UNSUPPORTED_SOURCE",
                                        "Paper ingestion failed"));
        var fifth = transactions.execute(status -> worker().claimOne(batch));
        assertThat((Object) fifth).isNotNull();
        UUID paperId = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO papers (id,project_id,canonical_title,content_sha256,created_at) VALUES (?,?,'Valid paper',?,?)",
                paperId,
                project,
                "a".repeat(64),
                OffsetDateTime.now());
        transactions.executeWithoutResult(
                status -> worker().finish(claims.get(1), paperId, null, null));
        for (var work : claims.subList(2, 4)) {
            transactions.executeWithoutResult(
                    status ->
                            worker().finish(
                                            work,
                                            null,
                                            "UNSUPPORTED_SOURCE",
                                            "Paper ingestion failed"));
        }
        transactions.executeWithoutResult(
                status ->
                        worker().finish(
                                        fifth,
                                        null,
                                        "UNSUPPORTED_SOURCE",
                                        "Paper ingestion failed"));
        var result = service.get(actor, project, batch);
        assertThat(result.status()).isEqualTo("PARTIAL");
        assertThat(result.completedItems()).isEqualTo(5);
        assertThat(result.items())
                .filteredOn(item -> item.status().equals("READY"))
                .singleElement()
                .extracting(PaperBatchService.ItemView::paperId)
                .isEqualTo(paperId);
        assertThat(result.items()).filteredOn(item -> item.status().equals("FAILED")).hasSize(4);
        insertBatch(UUID.randomUUID(), project, actor, "batch-key-2", "1".repeat(64), items);
    }

    @Test
    void concurrentItemCompletionAlwaysFinalizesBatch() throws Exception {
        UUID actor = UUID.randomUUID();
        UUID project = seedProject(actor);
        UUID batch = UUID.randomUUID();
        insertBatch(
                batch,
                project,
                actor,
                "race-key-1",
                "2".repeat(64),
                Collections.nCopies(2, new PaperImportRequest(ImportMethod.DOI, "10.1234/paper")));
        var worker = worker();
        var first = transactions.execute(status -> worker.claimOne(batch));
        var second = transactions.execute(status -> worker.claimOne(batch));
        assertThat(first).isNotNull();
        assertThat(second).isNotNull();
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var firstDone =
                    pool.submit(
                            () -> {
                                start.await();
                                transactions.executeWithoutResult(
                                        status ->
                                                worker.finish(
                                                        first,
                                                        null,
                                                        "UNSUPPORTED_SOURCE",
                                                        "Paper ingestion failed"));
                                return true;
                            });
            var secondDone =
                    pool.submit(
                            () -> {
                                start.await();
                                transactions.executeWithoutResult(
                                        status ->
                                                worker.finish(
                                                        second,
                                                        null,
                                                        "UNSUPPORTED_SOURCE",
                                                        "Paper ingestion failed"));
                                return true;
                            });
            start.countDown();
            assertThat(firstDone.get(10, TimeUnit.SECONDS)).isTrue();
            assertThat(secondDone.get(10, TimeUnit.SECONDS)).isTrue();
        } finally {
            pool.shutdownNow();
            worker.stop();
        }
        var result = service.get(actor, project, batch);
        assertThat(result.status()).isEqualTo("FAILED");
        assertThat(result.completedItems()).isEqualTo(2);
    }

    @Test
    void cancellationStopsUnstartedAndInFlightItemsAtEveryCheckpoint() {
        UUID actor = UUID.randomUUID();
        UUID project = seedProject(actor);
        UUID batch = UUID.randomUUID();
        insertBatch(
                batch,
                project,
                actor,
                "cancel-key-1",
                "3".repeat(64),
                Collections.nCopies(3, new PaperImportRequest(ImportMethod.DOI, "10.1234/paper")));
        var worker = worker();
        var work = transactions.execute(status -> worker.claimOne(batch));
        assertThat(work).isNotNull();
        var requested = service.cancel(actor, project, batch);
        assertThat(requested.status()).isEqualTo("CANCEL_REQUESTED");
        assertThat(requested.items())
                .filteredOn(item -> item.status().equals("CANCELLED"))
                .hasSize(2);
        for (var stage : PaperIngestionCheckpoint.Stage.values()) {
            assertThatThrownBy(() -> worker.check(work, stage))
                    .isInstanceOf(PaperBatchCancelledException.class);
        }
        transactions.executeWithoutResult(
                status -> worker.finish(work, null, "CANCELLED", "Paper ingestion cancelled"));
        assertThat(service.get(actor, project, batch).status()).isEqualTo("CANCELLED");
        worker.stop();
    }

    @Test
    void expiredClaimIsReplayedAndStaleCompletionCannotChangeOutcome() {
        UUID actor = UUID.randomUUID();
        UUID project = seedProject(actor);
        UUID batch = UUID.randomUUID();
        insertBatch(
                batch,
                project,
                actor,
                "replay-key-1",
                "4".repeat(64),
                Collections.nCopies(1, new PaperImportRequest(ImportMethod.DOI, "10.1234/paper")));
        var worker = worker();
        var old = transactions.execute(status -> worker.claimOne(batch));
        jdbc.update(
                "UPDATE paper_ingestion_batch_items SET lease_until=now()-interval '1 second' WHERE id=?",
                old.id());
        var replay = transactions.execute(status -> worker.claimOne(batch));
        assertThat(replay.claimVersion()).isEqualTo(old.claimVersion() + 1);
        transactions.executeWithoutResult(
                status -> worker.finish(old, null, "UNSUPPORTED_SOURCE", "Paper ingestion failed"));
        assertThat(service.get(actor, project, batch).completedItems()).isZero();
        transactions.executeWithoutResult(
                status ->
                        worker.finish(
                                replay, null, "UNSUPPORTED_SOURCE", "Paper ingestion failed"));
        assertThat(service.get(actor, project, batch).status()).isEqualTo("FAILED");
        worker.stop();
    }

    @Test
    void boundedTransientRetryEventuallyFailsWithoutDuplicatingItem() {
        UUID actor = UUID.randomUUID();
        UUID project = seedProject(actor);
        UUID batch = UUID.randomUUID();
        insertBatch(
                batch,
                project,
                actor,
                "retry-key-1",
                "5".repeat(64),
                Collections.nCopies(1, new PaperImportRequest(ImportMethod.DOI, "10.1234/paper")));
        var worker = worker();
        for (int attempt = 1; attempt <= 4; attempt++) {
            var work = transactions.execute(status -> worker.claimOne(batch));
            assertThat(work).isNotNull();
            assertThat(work.claimVersion()).isEqualTo(attempt);
            transactions.executeWithoutResult(
                    status ->
                            worker.finish(
                                    work,
                                    null,
                                    "SOURCE_RETRIEVAL_FAILED",
                                    "Paper ingestion failed",
                                    true));
            if (attempt < 4) {
                assertThat(service.get(actor, project, batch).status()).isEqualTo("RUNNING");
                jdbc.update(
                        "UPDATE paper_ingestion_batch_items SET next_attempt_at=now() WHERE id=?",
                        work.id());
            }
        }
        var result = service.get(actor, project, batch);
        assertThat(result.status()).isEqualTo("FAILED");
        assertThat(result.items()).hasSize(1);
        worker.stop();
    }

    @Test
    void finalizationStartedBeforeCancelCanReplayAndComplete() {
        UUID actor = UUID.randomUUID();
        UUID project = seedProject(actor);
        UUID batch = UUID.randomUUID();
        insertBatch(
                batch,
                project,
                actor,
                "finalize-key-1",
                "6".repeat(64),
                Collections.nCopies(1, new PaperImportRequest(ImportMethod.DOI, "10.1234/paper")));
        var worker = worker();
        var first = transactions.execute(status -> worker.claimOne(batch));
        worker.check(first, PaperIngestionCheckpoint.Stage.BEFORE_FINALIZATION);
        assertThat(service.cancel(actor, project, batch).status()).isEqualTo("CANCEL_REQUESTED");
        transactions.executeWithoutResult(
                status ->
                        worker.finish(
                                first,
                                null,
                                "SOURCE_RETRIEVAL_FAILED",
                                "Paper ingestion failed",
                                true));
        jdbc.update(
                "UPDATE paper_ingestion_batch_items SET next_attempt_at=now() WHERE id=?",
                first.id());
        var replay = transactions.execute(status -> worker.claimOne(batch));
        assertThat(replay).isNotNull();
        worker.check(replay, PaperIngestionCheckpoint.Stage.BEFORE_FETCH);
        UUID paperId = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO papers (id,project_id,canonical_title,content_sha256,created_at) VALUES (?,?,'Valid paper',?,?)",
                paperId,
                project,
                "b".repeat(64),
                OffsetDateTime.now());
        transactions.executeWithoutResult(status -> worker.finish(replay, paperId, null, null));
        var result = service.get(actor, project, batch);
        assertThat(result.status()).isEqualTo("SUCCEEDED");
        assertThat(result.items().getFirst().paperId()).isEqualTo(paperId);
        worker.stop();
    }

    private PaperBatchWorker worker() {
        return new PaperBatchWorker(
                papers,
                mock(PaperIngestionService.class),
                transactions,
                mock(PaperStoragePort.class));
    }

    private PaperBatchWorker worker(PaperStoragePort storage) {
        return new PaperBatchWorker(
                papers, mock(PaperIngestionService.class), transactions, storage);
    }

    private PaperStoragePort deletingStorage(Set<String> objects) {
        PaperStoragePort storage = mock(PaperStoragePort.class);
        doAnswer(
                        invocation -> {
                            objects.remove(invocation.getArgument(0));
                            return null;
                        })
                .when(storage)
                .delete(org.mockito.ArgumentMatchers.anyString());
        return storage;
    }

    @Test
    void crashBeforeAndAfterObjectWritesIsCleanedOnRepeatedRedelivery() {
        for (int writtenObjects = 0; writtenObjects <= 2; writtenObjects++) {
            UUID actor = UUID.randomUUID();
            UUID project = seedProject(actor);
            UUID batch = UUID.randomUUID();
            insertBatch(
                    batch,
                    project,
                    actor,
                    "crash-key-" + writtenObjects,
                    "8".repeat(64),
                    List.of(new PaperImportRequest(ImportMethod.DOI, "10.1234/paper")));
            Set<String> objects = new HashSet<>();
            var worker = worker(deletingStorage(objects));
            try {
                var first = transactions.execute(status -> worker.claimOne(batch));
                String staging = "projects/" + project + "/ingestion/crash/staging/source.pdf";
                String finalKey = "projects/" + project + "/papers/crash/sources/source.pdf";
                worker.recordObjectIntent(first, staging, finalKey, "a".repeat(64), 10);
                assertThat(
                                jdbc.queryForObject(
                                        "SELECT count(*) FROM paper_ingestion_object_intents WHERE batch_item_id=? AND claim_version=?",
                                        Integer.class,
                                        first.id(),
                                        first.claimVersion()))
                        .isEqualTo(1);
                if (writtenObjects >= 1) objects.add(staging);
                if (writtenObjects >= 2) objects.add(finalKey);
                jdbc.update(
                        "UPDATE paper_ingestion_batch_items SET lease_until=now()-interval '1 second' WHERE id=?",
                        first.id());
                var replay = transactions.execute(status -> worker.claimOne(batch));
                assertThat(replay.claimVersion()).isEqualTo(first.claimVersion() + 1);
                worker.cleanupOrphans();
                assertThat(objects).isEmpty();
                jdbc.update(
                        "UPDATE paper_ingestion_object_intents SET next_cleanup_at=now() WHERE batch_item_id=?",
                        first.id());
                objects.add(staging);
                objects.add(finalKey);
                worker.cleanupOrphans();
                assertThat(objects).isEmpty();
                transactions.executeWithoutResult(
                        status ->
                                worker.finish(
                                        replay,
                                        null,
                                        "UNSUPPORTED_SOURCE",
                                        "Paper ingestion failed"));
            } finally {
                worker.stop();
            }
        }
    }

    @Test
    void cancellationAndOrphanCleanupCanRaceWithoutLeavingObjects() throws Exception {
        UUID actor = UUID.randomUUID();
        UUID project = seedProject(actor);
        UUID batch = UUID.randomUUID();
        insertBatch(
                batch,
                project,
                actor,
                "cleanup-cancel-race",
                "e".repeat(64),
                List.of(new PaperImportRequest(ImportMethod.DOI, "10.1234/paper")));
        Set<String> objects = new HashSet<>();
        var worker = worker(deletingStorage(objects));
        try {
            var first = transactions.execute(status -> worker.claimOne(batch));
            String staging = "projects/" + project + "/ingestion/race/staging/source.pdf";
            String finalKey = "projects/" + project + "/papers/race/sources/source.pdf";
            worker.recordObjectIntent(first, staging, finalKey, "e".repeat(64), 10);
            objects.add(staging);
            objects.add(finalKey);
            jdbc.update(
                    "UPDATE paper_ingestion_batch_items SET lease_until=now()-interval '1 second' WHERE id=?",
                    first.id());
            var replay = transactions.execute(status -> worker.claimOne(batch));
            var start = new CountDownLatch(1);
            var pool = Executors.newFixedThreadPool(2);
            try {
                var cancel =
                        pool.submit(
                                () -> {
                                    start.await();
                                    return service.cancel(actor, project, batch);
                                });
                var cleanup =
                        pool.submit(
                                () -> {
                                    start.await();
                                    worker.cleanupOrphans();
                                    return true;
                                });
                start.countDown();
                assertThat(cancel.get(10, TimeUnit.SECONDS).status()).isEqualTo("CANCEL_REQUESTED");
                assertThat(cleanup.get(10, TimeUnit.SECONDS)).isTrue();
            } finally {
                pool.shutdownNow();
            }
            transactions.executeWithoutResult(
                    status ->
                            worker.finish(replay, null, "CANCELLED", "Paper ingestion cancelled"));
            worker.cleanupOrphans();
            assertThat(objects).isEmpty();
            assertThat(service.get(actor, project, batch).status()).isEqualTo("CANCELLED");
        } finally {
            worker.stop();
        }
    }

    @Test
    void replayReconcilesCommittedPaperWithoutFetchingAgain() {
        UUID actor = UUID.randomUUID();
        UUID project = seedProject(actor);
        UUID batch = UUID.randomUUID();
        insertBatch(
                batch,
                project,
                actor,
                "committed-key-1",
                "7".repeat(64),
                Collections.nCopies(1, new PaperImportRequest(ImportMethod.DOI, "10.1234/paper")));
        Set<String> objects = new HashSet<>();
        var worker = worker(deletingStorage(objects));
        var first = transactions.execute(status -> worker.claimOne(batch));
        String staging = "projects/" + project + "/ingestion/committed/staging/source.pdf";
        String finalKey = "projects/" + project + "/papers/committed/sources/source.pdf";
        worker.recordObjectIntent(first, staging, finalKey, "c".repeat(64), 10);
        objects.add(staging);
        objects.add(finalKey);
        worker.check(first, PaperIngestionCheckpoint.Stage.BEFORE_FINALIZATION);

        UUID paperId = UUID.randomUUID();
        UUID memberId =
                jdbc.queryForObject(
                        "SELECT id FROM project_members WHERE project_id=? AND user_id=?",
                        UUID.class,
                        project,
                        actor);
        OffsetDateTime now = OffsetDateTime.now();
        jdbc.update(
                "INSERT INTO papers (id,project_id,canonical_title,content_sha256,created_at) VALUES (?,?,'Valid paper',?,?)",
                paperId,
                project,
                "c".repeat(64),
                now);
        UUID runId = UUID.randomUUID();
        jdbc.update(
                "INSERT INTO paper_ingestion_runs (id,project_id,paper_id,requested_by_member_id,method,source_reference,idempotency_key,request_hash,status,created_at,updated_at) VALUES (?,?,?,?,'DOI','10.1234/paper',?,?,'FINALIZED',?,?)",
                runId,
                project,
                paperId,
                memberId,
                batch + ":0",
                "d".repeat(64),
                now,
                now);
        jdbc.update(
                "INSERT INTO paper_sources (id,project_id,paper_id,ingestion_run_id,method,metadata_source,full_text_source,original_reference,retrieved_at,staging_object_key,final_object_key,mime_type,size_bytes,sha256,access_level,rights_basis,terms_checked_at,validation_summary,created_at) VALUES (?,?,?,?,'DOI','test','test','10.1234/paper',?,?,?,'application/pdf',10,?,'DOWNLOAD_ALLOWED','test',?,'{}'::jsonb,?)",
                UUID.randomUUID(),
                project,
                paperId,
                runId,
                now,
                staging,
                finalKey,
                "c".repeat(64),
                now,
                now);
        jdbc.update(
                "UPDATE paper_ingestion_batch_items SET lease_until=now()-interval '1 second' WHERE id=?",
                first.id());

        PaperBatchService.Work replay = transactions.execute(status -> worker.claimOne(batch));
        assertThat(replay).isNull();
        var result = service.get(actor, project, batch);
        assertThat(result.status()).isEqualTo("SUCCEEDED");
        assertThat(result.items().getFirst().paperId()).isEqualTo(paperId);
        worker.cleanupOrphans();
        assertThat(objects).containsExactly(finalKey);
        worker.stop();
    }

    private void insertBatch(
            UUID id,
            UUID project,
            UUID actor,
            String key,
            String hash,
            java.util.List<PaperImportRequest> items) {
        transactions.executeWithoutResult(
                status -> {
                    papers.insertBatch(id, project, actor, key, hash);
                    for (int i = 0; i < items.size(); i++) {
                        var item = items.get(i);
                        papers.insertBatchItem(
                                UUID.randomUUID(),
                                project,
                                id,
                                i,
                                item.method().name(),
                                item.reference());
                    }
                });
    }

    private UUID seedProject(UUID actor) {
        UUID domain = UUID.randomUUID();
        UUID project = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now();
        jdbc.update(
                "INSERT INTO users (id,normalized_email,display_name,system_role,status,created_at,updated_at) VALUES (?,?, 'Paper actor','RESEARCHER','ACTIVE',?,?)",
                actor,
                actor + "@example.test",
                now,
                now);
        jdbc.update(
                "INSERT INTO research_domains (id,code,name,status,created_at,updated_at) VALUES (?,?, 'Paper domain','ACTIVE',?,?)",
                domain,
                "paper-" + domain,
                now,
                now);
        jdbc.update(
                "INSERT INTO projects (id,name,research_domain_id,status,created_by_user_id,created_at,updated_at) VALUES (?,'Paper project',?,'ACTIVE',?,?,?)",
                project,
                domain,
                actor,
                now,
                now);
        jdbc.update(
                "INSERT INTO project_members (id,project_id,user_id,role,status,joined_at) VALUES (?,?,?,'OWNER','ACTIVE',?)",
                UUID.randomUUID(),
                project,
                actor,
                now);
        return project;
    }
}
