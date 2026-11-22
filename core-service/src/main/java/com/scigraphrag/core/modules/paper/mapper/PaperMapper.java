package com.scigraphrag.core.modules.paper.mapper;

import com.scigraphrag.core.config.mapping.CoreMapperConfig;
import com.scigraphrag.core.modules.paper.dto.request.PaperSearchRequest;
import com.scigraphrag.core.modules.paper.dto.response.PaperIngestionAcceptedResponse;
import com.scigraphrag.core.modules.paper.dto.response.PaperSearchCandidateResponse;
import com.scigraphrag.core.modules.paper.service.PaperIngestionService.IngestionResult;
import com.scigraphrag.core.modules.paper.service.port.PaperSourcePort.PaperSearchCandidate;
import com.scigraphrag.core.modules.paper.service.port.PaperSourcePort.PaperSearchQuery;
import java.util.List;
import org.mapstruct.Mapper;

@Mapper(config = CoreMapperConfig.class)
public interface PaperMapper {
    PaperSearchQuery toQuery(PaperSearchRequest request);

    PaperSearchCandidateResponse toResponse(PaperSearchCandidate candidate);

    List<PaperSearchCandidateResponse> toResponses(List<PaperSearchCandidate> candidates);

    PaperIngestionAcceptedResponse toResponse(IngestionResult result);
}
