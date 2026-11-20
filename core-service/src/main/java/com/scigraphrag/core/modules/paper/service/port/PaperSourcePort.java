package com.scigraphrag.core.modules.paper.service.port;

import java.util.List;

/** Outbound paper discovery boundary. Provider adapters are owned by PAPER-102. */
public interface PaperSourcePort {
    List<PaperSearchCandidate> search(PaperSearchQuery query);

    record PaperSearchQuery(String query, Integer yearFrom, Integer yearTo, List<String> sources) {}

    record PaperSearchCandidate(
            String candidateId,
            String title,
            String source,
            String sourceReference,
            String doi,
            String arxivId,
            Integer publicationYear,
            FullTextAvailability fullTextAvailability) {}

    enum FullTextAvailability {
        AVAILABLE,
        UNAVAILABLE,
        UNKNOWN
    }
}
