package com.scigraphrag.core.modules.paper.dto.response;

import com.scigraphrag.core.modules.paper.enums.PaperIngestionMethod;
import java.util.UUID;

public record PaperIngestionAcceptedResponse(
        UUID ingestionRunId,
        UUID paperId,
        PaperIngestionMethod method,
        String status,
        String outcome) {}
