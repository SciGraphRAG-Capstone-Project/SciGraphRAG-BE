package com.scigraphrag.core.modules.paper.service;

import com.scigraphrag.core.modules.paper.dto.request.PaperImportRequest;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface PaperBatchService {
    record Work(
            UUID id,
            UUID batchId,
            UUID projectId,
            UUID actor,
            String method,
            String reference,
            int position,
            int claimVersion) {}

    BatchView create(UUID actor, UUID projectId, String key, List<PaperImportRequest> items);

    BatchView get(UUID actor, UUID projectId, UUID batchId);

    BatchView cancel(UUID actor, UUID projectId, UUID batchId);

    record ItemView(
            UUID itemId,
            String method,
            String reference,
            String status,
            UUID paperId,
            String outcomeCode,
            String message) {}

    record BatchView(
            UUID batchId,
            UUID projectId,
            String status,
            int totalItems,
            int completedItems,
            List<ItemView> items,
            Instant createdAt,
            Instant completedAt) {}
}
