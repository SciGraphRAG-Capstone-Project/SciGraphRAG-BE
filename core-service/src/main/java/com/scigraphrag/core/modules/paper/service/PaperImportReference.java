package com.scigraphrag.core.modules.paper.service;

import com.scigraphrag.core.modules.paper.enums.PaperIngestionMethod;
import java.util.Locale;
import java.util.regex.Pattern;

/** Canonicalizes a single selected source without resolving or fetching another source. */
public record PaperImportReference(PaperIngestionMethod method, String reference) {
    private static final Pattern DOI = Pattern.compile("(?i)^10\\.\\d{4,9}/[^\\s]+$");
    private static final Pattern ARXIV =
            Pattern.compile("(?i)^(?:\\d{4}\\.\\d{4,5}|[a-z][a-z.\\-]+/\\d{7})(?:v\\d+)?$");

    public PaperImportReference {
        if (method == null || method == PaperIngestionMethod.UPLOAD_PDF) {
            throw new IllegalArgumentException("An import method is required");
        }
        if (reference == null || reference.isBlank() || reference.length() > 2000) {
            throw new IllegalArgumentException("Invalid Paper reference");
        }
        reference = reference.trim();
        switch (method) {
            case DOI -> {
                reference =
                        reference
                                .replaceFirst("(?i)^https?://(?:dx\\.)?doi\\.org/", "")
                                .replaceFirst("(?i)^doi:", "")
                                .toLowerCase(Locale.ROOT);
                if (!DOI.matcher(reference).matches()) {
                    throw new IllegalArgumentException("Invalid DOI");
                }
            }
            case ARXIV_ID -> {
                reference =
                        reference
                                .replaceFirst("(?i)^https?://arxiv\\.org/abs/", "")
                                .replaceFirst("(?i)^arxiv:", "")
                                .toLowerCase(Locale.ROOT);
                if (!ARXIV.matcher(reference).matches()) {
                    throw new IllegalArgumentException("Invalid arXiv ID");
                }
            }
            case SEARCH_CANDIDATE -> {
                if (reference.length() > 255) {
                    throw new IllegalArgumentException("Invalid search candidate ID");
                }
            }
            default -> throw new IllegalArgumentException("Unsupported import method");
        }
    }
}
