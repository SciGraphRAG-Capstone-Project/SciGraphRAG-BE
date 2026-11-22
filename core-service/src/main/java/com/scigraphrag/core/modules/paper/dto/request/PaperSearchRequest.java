package com.scigraphrag.core.modules.paper.dto.request;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;

public record PaperSearchRequest(
        @NotBlank @Size(min = 2, max = 1000) String query,
        @Min(1000) @Max(3000) Integer yearFrom,
        @Min(1000) @Max(3000) Integer yearTo,
        @Size(max = 1) List<@Pattern(regexp = "SEMANTIC_SCHOLAR") String> sources) {
    @AssertTrue public boolean isYearRangeValid() {
        return yearFrom == null || yearTo == null || yearFrom <= yearTo;
    }
}
