package com.scigraphrag.core.modules.project.controller;

import com.scigraphrag.core.common.api.ApiResponse;
import com.scigraphrag.core.common.web.CurrentUserId;
import com.scigraphrag.core.modules.project.dto.request.*;
import com.scigraphrag.core.modules.project.dto.response.*;
import com.scigraphrag.core.modules.project.enums.ProjectStatus;
import com.scigraphrag.core.modules.project.mapper.ProjectMapper;
import com.scigraphrag.core.modules.project.service.ProjectService;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

@RestController
@Validated
@RequiredArgsConstructor
public class ProjectController {
    private final ProjectService service;
    private final ProjectMapper mapper;

    @GetMapping("/api/v1/research-domains")
    public ApiResponse<List<ResearchDomainResponse>> listDomains(
            @RequestParam(required = false) UUID parentId,
            @RequestParam(required = false) @Size(min = 2, max = 100) String query) {
        return ApiResponse.of(
                200,
                "Research domains retrieved",
                mapper.toDomainResponses(service.listDomains(parentId, query)));
    }

    @GetMapping("/api/v1/projects")
    public ApiResponse<ProjectPageResponse> listProjects(
            @Parameter(hidden = true) @CurrentUserId UUID userId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            @RequestParam(required = false) ProjectStatus status) {
        return ApiResponse.of(
                200,
                "Projects retrieved",
                mapper.toResponse(service.listProjects(userId, page, size, status)));
    }

    @PostMapping("/api/v1/projects")
    public ResponseEntity<ApiResponse<ProjectResponse>> createProject(
            @Parameter(hidden = true) @CurrentUserId UUID userId,
            @RequestHeader("Idempotency-Key") @Pattern(regexp = "^[A-Za-z0-9._:-]{8,128}$") String idempotencyKey,
            @Valid @RequestBody CreateProjectRequest request) {
        ProjectResponse response =
                mapper.toResponse(
                        service.createProject(userId, idempotencyKey, mapper.toDraft(request)));
        return ResponseEntity.status(201).body(ApiResponse.of(201, "Project created", response));
    }

    @GetMapping("/api/v1/projects/{projectId}")
    public ApiResponse<ProjectResponse> getProject(
            @Parameter(hidden = true) @CurrentUserId UUID userId, @PathVariable UUID projectId) {
        return ApiResponse.of(
                200, "Project retrieved", mapper.toResponse(service.getProject(userId, projectId)));
    }

    @PatchMapping("/api/v1/projects/{projectId}")
    public ApiResponse<ProjectResponse> updateProject(
            @Parameter(hidden = true) @CurrentUserId UUID userId,
            @PathVariable UUID projectId,
            @Valid @RequestBody UpdateProjectRequest request) {
        return ApiResponse.of(
                200,
                "Project updated",
                mapper.toResponse(
                        service.updateProject(
                                userId,
                                projectId,
                                request.name(),
                                request.description(),
                                request.researchDomainId(),
                                request.researchDomainId() != null)));
    }

    @PostMapping("/api/v1/projects/{projectId}/archive")
    public ApiResponse<ProjectResponse> archiveProject(
            @Parameter(hidden = true) @CurrentUserId UUID userId, @PathVariable UUID projectId) {
        return ApiResponse.of(
                200,
                "Project archived",
                mapper.toResponse(service.archiveProject(userId, projectId)));
    }

    @PostMapping("/api/v1/projects/{projectId}/activate")
    public ApiResponse<ProjectResponse> activateProject(
            @Parameter(hidden = true) @CurrentUserId UUID userId, @PathVariable UUID projectId) {
        return ApiResponse.of(
                200,
                "Project activated",
                mapper.toResponse(service.activateProject(userId, projectId)));
    }

    @PostMapping("/api/v1/projects/{projectId}/unarchive")
    public ApiResponse<ProjectResponse> unarchiveProject(
            @Parameter(hidden = true) @CurrentUserId UUID userId, @PathVariable UUID projectId) {
        return ApiResponse.of(
                200,
                "Project unarchived",
                mapper.toResponse(service.unarchiveProject(userId, projectId)));
    }

    @DeleteMapping("/api/v1/projects/{projectId}")
    public ApiResponse<Void> moveToRecycleBin(
            @Parameter(hidden = true) @CurrentUserId UUID userId, @PathVariable UUID projectId) {
        service.moveToRecycleBin(userId, projectId);
        return ApiResponse.of(200, "Project moved to Recycle Bin", null);
    }

    @PostMapping("/api/v1/projects/{projectId}/restore")
    public ApiResponse<ProjectResponse> restoreProject(
            @Parameter(hidden = true) @CurrentUserId UUID userId, @PathVariable UUID projectId) {
        return ApiResponse.of(
                200,
                "Project restored",
                mapper.toResponse(service.restoreProject(userId, projectId)));
    }

    @DeleteMapping("/api/v1/projects/{projectId}/permanent-delete")
    public ResponseEntity<Void> permanentlyDeleteProject(
            @Parameter(hidden = true) @CurrentUserId UUID userId, @PathVariable UUID projectId) {
        service.permanentlyDeleteProject(userId, projectId);
        return ResponseEntity.noContent().build();
    }
}
