package com.scigraphrag.core.modules.paper.dto.response;

import com.scigraphrag.core.modules.paper.enums.PaperIngestionMethod;
import java.util.UUID;

public record PaperIngestionAcceptedResponse(
        UUID ingestionRunId, PaperIngestionMethod method, String status) {}
