package com.scigraphrag.core.modules.paper.controller;

import com.scigraphrag.core.common.api.ApiResponse;
import com.scigraphrag.core.common.web.CurrentUserId;
import com.scigraphrag.core.modules.paper.dto.request.PaperImportRequest;
import com.scigraphrag.core.modules.paper.dto.request.UploaderRightsAttestation;
import com.scigraphrag.core.modules.paper.dto.response.PaperIngestionAcceptedResponse;
import com.scigraphrag.core.modules.paper.enums.PaperIngestionMethod;
import com.scigraphrag.core.modules.paper.mapper.PaperMapper;
import com.scigraphrag.core.modules.paper.service.PaperIngestionService;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import java.io.IOException;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@Validated
@RequiredArgsConstructor
public class PaperIngestionController {
    private final PaperIngestionService service;
    private final PaperMapper mapper;

    @PostMapping(
            value = "/api/v1/projects/{projectId}/papers/upload",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiResponse<PaperIngestionAcceptedResponse>> upload(
            @Parameter(hidden = true) @CurrentUserId UUID actorUserId,
            @PathVariable UUID projectId,
            @RequestHeader("Idempotency-Key") @Pattern(regexp = "^[A-Za-z0-9._:-]{8,128}$") String idempotencyKey,
            @RequestPart("file") MultipartFile file,
            @Valid @RequestPart("rightsAttestation") UploaderRightsAttestation attestation)
            throws IOException {
        try (var content = file.getInputStream()) {
            var result =
                    service.upload(
                            actorUserId,
                            projectId,
                            idempotencyKey,
                            attestation.statementVersion(),
                            Boolean.TRUE.equals(attestation.accepted()),
                            attestation.requestedAccessLevel(),
                            content);
            return ResponseEntity.accepted()
                    .body(
                            ApiResponse.of(
                                    202, "Paper ingestion accepted", mapper.toResponse(result)));
        }
    }

    @PostMapping(
            value = "/api/v1/projects/{projectId}/papers/import",
            consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<PaperIngestionAcceptedResponse>> importPaper(
            @Parameter(hidden = true) @CurrentUserId UUID actorUserId,
            @PathVariable UUID projectId,
            @RequestHeader("Idempotency-Key") @Pattern(regexp = "^[A-Za-z0-9._:-]{8,128}$") String idempotencyKey,
            @Valid @RequestBody PaperImportRequest request)
            throws IOException {
        var result =
                service.importPaper(
                        actorUserId,
                        projectId,
                        idempotencyKey,
                        PaperIngestionMethod.valueOf(request.method().name()),
                        request.reference());
        return ResponseEntity.accepted()
                .body(ApiResponse.of(202, "Paper ingestion accepted", mapper.toResponse(result)));
    }
}
