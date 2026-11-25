package com.scigraphrag.core.modules.paper.service;

import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.paper.enums.PaperIngestionMethod;
import com.scigraphrag.core.modules.paper.exception.PaperBatchCancelledException;
import com.scigraphrag.core.modules.paper.exception.PaperBatchStaleClaimException;
import com.scigraphrag.core.modules.paper.repository.PaperJpaRepository;
import com.scigraphrag.core.modules.paper.service.PaperBatchService.Work;
import com.scigraphrag.core.modules.paper.service.port.PaperStoragePort;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@Profile("!test")
@RequiredArgsConstructor
@Slf4j
public class PaperBatchWorker {
    private final PaperJpaRepository papers;
    private final PaperIngestionService ingestion;
    private final TransactionTemplate transactions;
    private final PaperStoragePort storage;
    private final Semaphore capacity = new Semaphore(4);
    private final ExecutorService executor = Executors.newFixedThreadPool(4);
    private final ScheduledExecutorService heartbeats = Executors.newScheduledThreadPool(1);
    private final AtomicInteger nextBatch = new AtomicInteger();

    @Scheduled(fixedDelayString = "${core.paper.batch-poll-interval-ms:1000}")
    public void dispatch() {
        List<UUID> active = new ArrayList<>(papers.activeBatchIds());
        if (active.isEmpty()) return;
        Collections.rotate(active, -Math.floorMod(nextBatch.getAndIncrement(), active.size()));
        for (UUID batchId : active) {
            if (!capacity.tryAcquire()) return;
            Work work;
            try {
                work = transactions.execute(status -> claimOne(batchId));
            } catch (RuntimeException failure) {
                capacity.release();
                throw failure;
            }
            if (work == null) {
                capacity.release();
                continue;
            }
            executor.execute(
                    () -> {
                        try {
                            process(work);
                        } finally {
                            capacity.release();
                        }
                    });
        }
    }

    @Scheduled(fixedDelayString = "${core.paper.batch-cleanup-interval-ms:60000}")
    public void cleanupOrphans() {
        for (UUID intentId : papers.cleanupObjectIntentIds()) {
            try {
                transactions.executeWithoutResult(status -> cleanupOne(intentId));
            } catch (RuntimeException failure) {
                log.warn("Paper object cleanup failed for intent {}", intentId, failure);
            }
        }
    }

    void cleanupOne(UUID intentId) {
        UUID batchId = papers.batchIdForObjectIntent(intentId);
        if (batchId == null) return;
        papers.lockBatchForFinish(batchId);
        var intent = papers.lockObjectIntent(intentId);
        if (intent == null
                || (intent.getClaimVersion().equals(intent.getItemClaimVersion())
                        && !List.of("READY", "PARTIAL", "FAILED", "CANCELLED")
                                .contains(intent.getItemStatus()))) return;
        storage.delete(intent.getStagingObjectKey());
        if (!papers.isFinalObjectReferenced(intent.getProjectId(), intent.getFinalObjectKey())) {
            storage.delete(intent.getFinalObjectKey());
        }
        papers.deferObjectIntentCleanup(intentId);
    }

    Work claimOne(UUID batchId) {
        var batch = papers.lockActiveBatch(batchId);
        if (batch == null) return null;
        boolean cancelling = "CANCEL_REQUESTED".equals(batch.getStatus());
        if (cancelling) {
            papers.cancelExpiredBatchItems(batchId);
            completeIfDone(batchId, true);
        }
        if (papers.countRunningBatchItems(batch.getProjectId()) >= 4) return null;
        var item = papers.lockNextBatchItem(batchId, cancelling);
        if (item == null) return null;
        papers.markBatchItemFetching(item.getId());
        if (!cancelling) papers.markBatchRunning(batchId);
        Work work =
                new Work(
                        item.getId(),
                        batchId,
                        batch.getProjectId(),
                        batch.getActorUserId(),
                        item.getMethod(),
                        item.getReference(),
                        item.getPosition(),
                        item.getClaimVersion() + 1);
        UUID committedPaper =
                papers.paperIdForBatchItem(
                        batch.getProjectId(), batchId + ":" + item.getPosition());
        if (committedPaper != null) {
            finish(work, committedPaper, null, null);
            return null;
        }
        return work;
    }

    private void process(Work work) {
        String key = work.batchId() + ":" + work.position();
        UUID paperId = null;
        String code = null;
        String message = null;
        boolean transientFailure = false;
        ScheduledFuture<?> heartbeat =
                heartbeats.scheduleAtFixedRate(
                        () ->
                                transactions.executeWithoutResult(
                                        status ->
                                                papers.renewBatchItemLease(
                                                        work.id(), work.claimVersion())),
                        60,
                        60,
                        TimeUnit.SECONDS);
        try {
            ingestion.importPaper(
                    work.actor(),
                    work.projectId(),
                    key,
                    PaperIngestionMethod.valueOf(work.method()),
                    work.reference(),
                    new PaperIngestionCheckpoint() {
                        @Override
                        public void check(Stage stage) {
                            PaperBatchWorker.this.check(work, stage);
                        }

                        @Override
                        public void recordObjectIntent(
                                String staging, String finalKey, String sha256, long size) {
                            PaperBatchWorker.this.recordObjectIntent(
                                    work, staging, finalKey, sha256, size);
                        }
                    });
            paperId = papers.paperIdForBatchItem(work.projectId(), key);
        } catch (PaperBatchStaleClaimException stale) {
            return;
        } catch (PaperBatchCancelledException cancelled) {
            code = "CANCELLED";
            message = "Paper ingestion cancelled";
        } catch (ApiException rejected) {
            code = rejected.errorCode().name();
            message = "Paper ingestion failed";
            transientFailure = "SOURCE_RETRIEVAL_FAILED".equals(code);
        } catch (IOException failed) {
            code = "SOURCE_RETRIEVAL_FAILED";
            message = "Paper ingestion failed";
            transientFailure = true;
        } catch (RuntimeException failed) {
            code = "INTERNAL_ERROR";
            message = "Paper ingestion failed";
        } finally {
            heartbeat.cancel(false);
        }
        UUID finalPaperId = paperId;
        String finalCode = code;
        String finalMessage = message;
        boolean finalTransientFailure = transientFailure;
        transactions.executeWithoutResult(
                status ->
                        finish(work, finalPaperId, finalCode, finalMessage, finalTransientFailure));
    }

    void finish(Work work, UUID paperId, String outcomeCode, String message) {
        finish(work, paperId, outcomeCode, message, false);
    }

    void finish(
            Work work, UUID paperId, String outcomeCode, String message, boolean transientFailure) {
        papers.lockBatchForFinish(work.batchId());
        var checkpoint = papers.batchCheckpoint(work.batchId(), work.id());
        if (checkpoint == null || checkpoint.getClaimVersion() != work.claimVersion()) return;
        boolean cancelling = "CANCEL_REQUESTED".equals(checkpoint.getBatchStatus());
        if (cancelling && checkpoint.getFinalizationStartedAt() == null && paperId == null) {
            outcomeCode = "CANCELLED";
            message = "Paper ingestion cancelled";
        } else if (transientFailure && work.claimVersion() <= 3) {
            int delay =
                    switch (work.claimVersion()) {
                        case 1 -> 10;
                        case 2 -> 60;
                        default -> 300;
                    };
            if (papers.retryBatchItem(work.id(), work.claimVersion(), delay, outcomeCode) != 1)
                throw new IllegalStateException("Paper batch retry claim changed");
            return;
        }
        int updated =
                papers.finishBatchItem(
                        work.id(),
                        work.claimVersion(),
                        "CANCELLED".equals(outcomeCode)
                                ? "CANCELLED"
                                : paperId == null ? "FAILED" : "READY",
                        paperId,
                        outcomeCode,
                        message);
        if (updated != 1)
            throw new IllegalStateException("Paper batch item changed during finalization");
        completeIfDone(work.batchId(), cancelling);
    }

    private void completeIfDone(UUID batchId, boolean cancelling) {
        if (papers.countPendingBatchItems(batchId) == 0) {
            if (cancelling) {
                long cancelled = papers.countCancelledBatchItems(batchId);
                long total = papers.findBatchItems(batchId).size();
                if (cancelled > 0) {
                    papers.completeBatch(
                            batchId, cancelled == total ? "CANCELLED" : "PARTIALLY_CANCELLED");
                    return;
                }
            }
            long ready = papers.countReadyBatchItems(batchId);
            long failed = papers.countFailedBatchItems(batchId);
            String result = ready == 0 ? "FAILED" : failed == 0 ? "SUCCEEDED" : "PARTIAL";
            papers.completeBatch(batchId, result);
        }
    }

    void check(Work work, PaperIngestionCheckpoint.Stage stage) {
        if (stage == PaperIngestionCheckpoint.Stage.BEFORE_FINALIZATION) {
            transactions.executeWithoutResult(
                    status -> {
                        papers.lockBatchForFinish(work.batchId());
                        checkState(work, true);
                    });
        } else {
            checkState(work, false);
        }
    }

    void recordObjectIntent(Work work, String staging, String finalKey, String hash, long size) {
        transactions.executeWithoutResult(
                status -> {
                    papers.lockBatchForFinish(work.batchId());
                    checkState(work, false);
                    papers.insertObjectIntent(
                            UUID.randomUUID(),
                            work.projectId(),
                            work.id(),
                            work.claimVersion(),
                            staging,
                            finalKey,
                            hash,
                            size);
                });
    }

    private void checkState(Work work, boolean beginFinalization) {
        var state = papers.batchCheckpoint(work.batchId(), work.id());
        if (state == null
                || state.getClaimVersion() != work.claimVersion()
                || !"FETCHING".equals(state.getItemStatus()))
            throw new PaperBatchStaleClaimException();
        if (state.getFinalizationStartedAt() != null) return;
        if ("CANCEL_REQUESTED".equals(state.getBatchStatus()))
            throw new PaperBatchCancelledException();
        if (beginFinalization
                && papers.markBatchFinalizationStarted(work.id(), work.claimVersion()) != 1)
            throw new PaperBatchStaleClaimException();
    }

    @jakarta.annotation.PreDestroy
    public void stop() {
        executor.shutdown();
        heartbeats.shutdown();
    }
}
