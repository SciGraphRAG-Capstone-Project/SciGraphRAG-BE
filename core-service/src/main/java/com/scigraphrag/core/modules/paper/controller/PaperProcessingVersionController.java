package com.scigraphrag.core.modules.paper.controller;

import com.scigraphrag.core.common.api.ApiResponse;
import com.scigraphrag.core.common.web.CorrelationIdFilter;
import com.scigraphrag.core.common.web.CurrentUserId;
import com.scigraphrag.core.modules.paper.service.PaperProcessingVersionService;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Validated
@RequiredArgsConstructor
public class PaperProcessingVersionController {
    private final PaperProcessingVersionService service;

    @GetMapping("/api/v1/projects/{projectId}/papers/{paperId}/processing-versions")
    public ApiResponse<List<PaperProcessingVersionService.Version>> list(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @PathVariable UUID projectId,
            @PathVariable UUID paperId) {
        return ApiResponse.of(
                200,
                "Paper processing versions retrieved",
                service.list(actorId, projectId, paperId));
    }

    @GetMapping("/api/v1/projects/{projectId}/papers/{paperId}/processing-versions/{versionId}")
    public ApiResponse<PaperProcessingVersionService.Version> get(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @PathVariable UUID projectId,
            @PathVariable UUID paperId,
            @PathVariable UUID versionId) {
        return ApiResponse.of(
                200,
                "Paper processing version retrieved",
                service.get(actorId, projectId, paperId, versionId));
    }

    @PostMapping("/api/v1/projects/{projectId}/papers/{paperId}/processing-versions")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ApiResponse<PaperProcessingVersionService.Version> reprocess(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @RequestAttribute(CorrelationIdFilter.CORRELATION_ID_ATTRIBUTE) UUID correlationId,
            @PathVariable UUID projectId,
            @PathVariable UUID paperId,
            @RequestHeader("Idempotency-Key")
                    @Size(min = 8, max = 128) @Pattern(regexp = "^[A-Za-z0-9._:-]+$") String key) {
        return ApiResponse.of(
                202,
                "Paper reprocessing accepted",
                service.reprocess(actorId, projectId, paperId, correlationId, key));
    }
}
