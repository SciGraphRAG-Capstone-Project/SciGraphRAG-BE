package com.scigraphrag.core.modules.paper.controller;

import com.scigraphrag.core.common.api.ApiResponse;
import com.scigraphrag.core.common.web.CurrentUserId;
import com.scigraphrag.core.modules.paper.dto.request.PaperSearchRequest;
import com.scigraphrag.core.modules.paper.dto.response.PaperSearchCandidateResponse;
import com.scigraphrag.core.modules.paper.mapper.PaperMapper;
import com.scigraphrag.core.modules.paper.service.PaperSearchService;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class PaperSearchController {
    private final PaperSearchService service;
    private final PaperMapper mapper;

    @PostMapping("/api/v1/projects/{projectId}/paper-searches")
    public ApiResponse<List<PaperSearchCandidateResponse>> search(
            @Parameter(hidden = true) @CurrentUserId UUID actorUserId,
            @PathVariable UUID projectId,
            @Valid @RequestBody PaperSearchRequest request) {
        return ApiResponse.of(
                200,
                "Paper candidates retrieved",
                mapper.toResponses(
                        service.search(actorUserId, projectId, mapper.toQuery(request))));
    }
}
