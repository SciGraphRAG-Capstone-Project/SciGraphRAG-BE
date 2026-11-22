package com.scigraphrag.core.modules.paper.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record PaperImportRequest(
        @NotNull ImportMethod method, @NotBlank @Size(max = 2000) String reference) {
    public enum ImportMethod {
        DOI,
        ARXIV_ID,
        SEARCH_CANDIDATE
    }
}
