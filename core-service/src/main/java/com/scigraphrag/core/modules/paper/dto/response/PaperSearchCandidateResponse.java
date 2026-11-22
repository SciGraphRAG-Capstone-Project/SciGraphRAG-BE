package com.scigraphrag.core.modules.paper.dto.response;

import com.scigraphrag.core.modules.paper.service.port.PaperSourcePort.FullTextAvailability;

public record PaperSearchCandidateResponse(
        String candidateId,
        String title,
        String source,
        String sourceReference,
        String doi,
        String arxivId,
        Integer publicationYear,
        FullTextAvailability fullTextAvailability) {}
