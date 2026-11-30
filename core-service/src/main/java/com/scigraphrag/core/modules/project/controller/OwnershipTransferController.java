package com.scigraphrag.core.modules.project.controller;

import com.scigraphrag.core.common.api.ApiResponse;
import com.scigraphrag.core.common.web.CurrentUserId;
import com.scigraphrag.core.modules.project.dto.request.CreateOwnershipTransferRequest;
import com.scigraphrag.core.modules.project.dto.response.OwnershipTransferResponse;
import com.scigraphrag.core.modules.project.mapper.ProjectMapper;
import com.scigraphrag.core.modules.project.service.OwnershipTransferService;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
public class OwnershipTransferController {
    private final OwnershipTransferService service;
    private final ProjectMapper mapper;

    @GetMapping("/api/v1/projects/{projectId}/ownership-transfers/pending")
    public ApiResponse<OwnershipTransferResponse> pending(
            @Parameter(hidden = true) @CurrentUserId UUID userId, @PathVariable UUID projectId) {
        return ApiResponse.of(
                200,
                "Pending ownership transfer retrieved",
                mapper.toResponse(service.pending(userId, projectId)));
    }

    @PostMapping("/api/v1/projects/{projectId}/ownership-transfers")
    public ResponseEntity<ApiResponse<OwnershipTransferResponse>> create(
            @Parameter(hidden = true) @CurrentUserId UUID userId,
            @PathVariable UUID projectId,
            @Valid @RequestBody CreateOwnershipTransferRequest request) {
        OwnershipTransferResponse response =
                mapper.toResponse(service.create(userId, projectId, request.targetMemberId()));
        return ResponseEntity.status(201)
                .body(ApiResponse.of(201, "Ownership transfer created", response));
    }

    @PostMapping("/api/v1/ownership-transfers/{transferId}/accept")
    public ApiResponse<OwnershipTransferResponse> accept(
            @Parameter(hidden = true) @CurrentUserId UUID userId, @PathVariable UUID transferId) {
        return ApiResponse.of(
                200,
                "Ownership transfer accepted",
                mapper.toResponse(service.accept(userId, transferId)));
    }

    @PostMapping("/api/v1/ownership-transfers/{transferId}/decline")
    public ApiResponse<OwnershipTransferResponse> decline(
            @Parameter(hidden = true) @CurrentUserId UUID userId, @PathVariable UUID transferId) {
        return ApiResponse.of(
                200,
                "Ownership transfer declined",
                mapper.toResponse(service.decline(userId, transferId)));
    }

    @PostMapping("/api/v1/ownership-transfers/{transferId}/cancel")
    public ApiResponse<OwnershipTransferResponse> cancel(
            @Parameter(hidden = true) @CurrentUserId UUID userId, @PathVariable UUID transferId) {
        return ApiResponse.of(
                200,
                "Ownership transfer cancelled",
                mapper.toResponse(service.cancel(userId, transferId)));
    }
}
