package com.scigraphrag.core.modules.paper.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

public record BulkPaperIngestionRequest(
        @NotNull @Size(min = 1, max = 100) List<@Valid PaperImportRequest> items) {}
