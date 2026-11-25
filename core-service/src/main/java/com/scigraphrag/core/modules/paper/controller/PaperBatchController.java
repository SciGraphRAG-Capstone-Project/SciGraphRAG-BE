package com.scigraphrag.core.modules.paper.controller;

import com.scigraphrag.core.common.api.ApiResponse;
import com.scigraphrag.core.common.web.CurrentUserId;
import com.scigraphrag.core.modules.paper.dto.request.BulkPaperIngestionRequest;
import com.scigraphrag.core.modules.paper.service.PaperBatchService;
import com.scigraphrag.core.modules.paper.service.PaperBatchService.BatchView;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Validated
@RequiredArgsConstructor
public class PaperBatchController {
    private final PaperBatchService batches;

    @PostMapping("/api/v1/projects/{projectId}/paper-ingestion-batches")
    public ResponseEntity<ApiResponse<BatchView>> create(
            @Parameter(hidden = true) @CurrentUserId UUID actor,
            @PathVariable UUID projectId,
            @RequestHeader("Idempotency-Key") @Pattern(regexp = "^[A-Za-z0-9._:-]{8,128}$") String key,
            @Valid @RequestBody BulkPaperIngestionRequest request) {
        return ResponseEntity.accepted()
                .body(
                        ApiResponse.of(
                                202,
                                "Paper ingestion accepted",
                                batches.create(actor, projectId, key, request.items())));
    }

    @GetMapping("/api/v1/projects/{projectId}/paper-ingestion-batches/{batchId}")
    public ResponseEntity<ApiResponse<BatchView>> get(
            @Parameter(hidden = true) @CurrentUserId UUID actor,
            @PathVariable UUID projectId,
            @PathVariable UUID batchId) {
        return ResponseEntity.ok(
                ApiResponse.of(
                        200, "Paper ingestion batch", batches.get(actor, projectId, batchId)));
    }

    @PostMapping("/api/v1/projects/{projectId}/paper-ingestion-batches/{batchId}/cancel")
    public ResponseEntity<ApiResponse<BatchView>> cancel(
            @Parameter(hidden = true) @CurrentUserId UUID actor,
            @PathVariable UUID projectId,
            @PathVariable UUID batchId) {
        return ResponseEntity.ok(
                ApiResponse.of(
                        200,
                        "Paper ingestion cancellation requested",
                        batches.cancel(actor, projectId, batchId)));
    }
}
