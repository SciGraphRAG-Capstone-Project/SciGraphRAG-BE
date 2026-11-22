package com.scigraphrag.core.modules.paper.service.port;

import com.scigraphrag.core.modules.paper.service.PaperImportReference;
import java.util.List;
import java.util.Optional;

/** Outbound paper discovery boundary. Provider adapters are owned by PAPER-102. */
public interface PaperSourcePort {
    List<PaperSearchCandidate> search(PaperSearchQuery query);

    Optional<PaperSourceRecord> resolve(PaperImportReference reference);

    record PaperSearchQuery(String query, Integer yearFrom, Integer yearTo, List<String> sources) {
        public PaperSearchQuery {
            if (query == null || query.length() < 2 || query.length() > 1000 || query.isBlank()) {
                throw new IllegalArgumentException("Invalid Paper search query");
            }
            if ((yearFrom != null && (yearFrom < 1000 || yearFrom > 3000))
                    || (yearTo != null && (yearTo < 1000 || yearTo > 3000))
                    || (yearFrom != null && yearTo != null && yearFrom > yearTo)) {
                throw new IllegalArgumentException("Invalid Paper search year range");
            }
            sources = sources == null ? List.of() : List.copyOf(sources);
            if (sources.size() > 1
                    || sources.stream().anyMatch(value -> !"SEMANTIC_SCHOLAR".equals(value))) {
                throw new IllegalArgumentException("Invalid Paper search sources");
            }
        }
    }

    record PaperSearchCandidate(
            String candidateId,
            String title,
            String source,
            String sourceReference,
            String doi,
            String arxivId,
            Integer publicationYear,
            FullTextAvailability fullTextAvailability) {}

    record PaperSourceRecord(
            String providerId,
            String title,
            String doi,
            String arxivId,
            Integer publicationYear,
            String pdfUrl,
            String pdfLicense) {}

    enum FullTextAvailability {
        AVAILABLE,
        UNAVAILABLE,
        UNKNOWN
    }
}
