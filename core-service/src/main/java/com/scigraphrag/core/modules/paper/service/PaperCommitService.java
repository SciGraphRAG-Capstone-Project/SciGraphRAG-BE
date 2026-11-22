package com.scigraphrag.core.modules.paper.service;

import java.util.UUID;

/** Database transaction after validated S3 final object exists. */
public interface PaperCommitService {
    UUID commit(PreparedPaper paper);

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
