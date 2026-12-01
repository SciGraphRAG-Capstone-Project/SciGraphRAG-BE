package com.scigraphrag.core.modules.paper.service;

import com.scigraphrag.core.modules.paper.enums.PaperIngestionMethod;
import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;

public interface PaperIngestionService {
    IngestionResult upload(
            UUID actorUserId,
            UUID projectId,
            String idempotencyKey,
            String originalFilename,
            InputStream file)
            throws IOException;

    IngestionResult importPaper(
            UUID actorUserId,
            UUID projectId,
            String idempotencyKey,
            PaperIngestionMethod method,
            String reference)
            throws IOException;

    IngestionResult importPaper(
            UUID actorUserId,
            UUID projectId,
            String idempotencyKey,
            PaperIngestionMethod method,
            String reference,
            PaperIngestionCheckpoint checkpoint)
            throws IOException;

    record IngestionResult(
            UUID ingestionRunId,
            UUID paperId,
            PaperIngestionMethod method,
            String status,
            String outcome) {}
}
