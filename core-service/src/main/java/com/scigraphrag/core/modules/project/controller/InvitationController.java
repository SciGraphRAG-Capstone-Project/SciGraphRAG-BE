package com.scigraphrag.core.modules.project.controller;

import com.scigraphrag.core.common.api.ApiResponse;
import com.scigraphrag.core.common.web.CurrentUserId;
import com.scigraphrag.core.modules.project.dto.request.CreateInvitationRequest;
import com.scigraphrag.core.modules.project.dto.response.*;
import com.scigraphrag.core.modules.project.mapper.ProjectMapper;
import com.scigraphrag.core.modules.project.service.InvitationService;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

@RestController
@Validated
@RequiredArgsConstructor
public class InvitationController {
    private final InvitationService service;
    private final ProjectMapper mapper;

    @GetMapping("/api/v1/projects/{projectId}/invitations")
    public ApiResponse<InvitationPageResponse> list(
            @Parameter(hidden = true) @CurrentUserId UUID actorUserId,
            @PathVariable UUID projectId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return ApiResponse.of(
                200,
                "Project invitations retrieved",
                mapper.toResponse(service.list(actorUserId, projectId, page, size)));
    }

    @PostMapping("/api/v1/projects/{projectId}/invitations")
    public ResponseEntity<ApiResponse<ProjectInvitationResponse>> create(
            @Parameter(hidden = true) @CurrentUserId UUID actorUserId,
            @PathVariable UUID projectId,
            @RequestHeader("Idempotency-Key") @Pattern(regexp = "^[A-Za-z0-9._:-]{8,128}$") String idempotencyKey,
            @Valid @RequestBody CreateInvitationRequest request) {
        ProjectInvitationResponse response =
                mapper.toResponse(
                        service.create(
                                        actorUserId,
                                        projectId,
                                        idempotencyKey,
                                        mapper.toDraft(request))
                                .invitation());
        return ResponseEntity.status(201)
                .body(ApiResponse.of(201, "Project invitation created", response));
    }

    @DeleteMapping("/api/v1/projects/{projectId}/invitations/{invitationId}")
    public ApiResponse<ProjectInvitationResponse> revoke(
            @Parameter(hidden = true) @CurrentUserId UUID actorUserId,
            @PathVariable UUID projectId,
            @PathVariable UUID invitationId) {
        return ApiResponse.of(
                200,
                "Project invitation revoked",
                mapper.toResponse(service.revoke(actorUserId, projectId, invitationId)));
    }

    @PostMapping("/api/v1/project-invitations/{invitationToken}/accept")
    public ApiResponse<ProjectMembershipResponse> accept(
            @Parameter(hidden = true) @CurrentUserId UUID actorUserId,
            @PathVariable @Size(min = 32, max = 512) String invitationToken) {
        return ApiResponse.of(
                200,
                "Project invitation accepted",
                mapper.toResponse(service.accept(actorUserId, invitationToken)));
    }

    @GetMapping("/api/v1/project-invitations/{invitationToken}")
    public ApiResponse<ProjectInvitationPreviewResponse> preview(
            @Parameter(hidden = true) @CurrentUserId UUID actorUserId,
            @PathVariable @Size(min = 32, max = 512) String invitationToken) {
        return ApiResponse.of(
                200,
                "Project invitation retrieved",
                mapper.toResponse(service.preview(actorUserId, invitationToken)));
    }

    @PostMapping("/api/v1/project-invitations/{invitationToken}/decline")
    public ApiResponse<Void> decline(
            @Parameter(hidden = true) @CurrentUserId UUID actorUserId,
            @PathVariable @Size(min = 32, max = 512) String invitationToken) {
        service.decline(actorUserId, invitationToken);
        return ApiResponse.of(200, "Project invitation declined", null);
    }
}
