package com.scigraphrag.core.modules.paper.service;

import java.util.UUID;

/** Database transaction after validated S3 final object exists. */
public interface PaperCommitService {
    UUID commit(PreparedPaper paper);

    default UUID commit(PreparedPaper paper, PaperIngestionCheckpoint checkpoint) {
        checkpoint.check(PaperIngestionCheckpoint.Stage.BEFORE_FINALIZATION);
        return commit(paper);
    }

    default boolean referencesObject(UUID projectId, String objectKey) {
        return false;
    }

    record PreparedPaper(
            PaperFinalizationService.PaperInput input,
            UUID runId,
            UUID paperId,
            UUID sourceId,
            String staging,
            String finalKey,
            String hash,
            String requestHash,
            long size) {}
}
