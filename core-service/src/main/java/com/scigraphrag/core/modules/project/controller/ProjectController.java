package com.scigraphrag.core.modules.project.controller;

import com.scigraphrag.core.common.api.ApiResponse;
import com.scigraphrag.core.common.web.CurrentUserId;
import com.scigraphrag.core.modules.project.dto.request.*;
import com.scigraphrag.core.modules.project.dto.response.*;
import com.scigraphrag.core.modules.project.enums.ProjectStatus;
import com.scigraphrag.core.modules.project.mapper.ProjectMapper;
import com.scigraphrag.core.modules.project.service.ProjectService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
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
            @RequestParam(required = false) String query) {
        return ApiResponse.of(
                200,
                "Research domains retrieved",
                mapper.toDomainResponses(service.listDomains(parentId, query)));
    }

    @GetMapping("/api/v1/projects")
    public ApiResponse<ProjectPageResponse> listProjects(
            @CurrentUserId UUID userId,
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
            @CurrentUserId UUID userId,
            @RequestHeader("Idempotency-Key") @Pattern(regexp = "^[A-Za-z0-9._:-]{8,128}$") String idempotencyKey,
            @Valid @RequestBody CreateProjectRequest request) {
        ProjectResponse response =
                mapper.toResponse(
                        service.createProject(userId, idempotencyKey, mapper.toDraft(request)));
        return ResponseEntity.status(201).body(ApiResponse.of(201, "Project created", response));
    }

    @GetMapping("/api/v1/projects/{projectId}")
    public ApiResponse<ProjectResponse> getProject(
            @CurrentUserId UUID userId, @PathVariable UUID projectId) {
        return ApiResponse.of(
                200, "Project retrieved", mapper.toResponse(service.getProject(userId, projectId)));
    }

    @PatchMapping("/api/v1/projects/{projectId}")
    public ApiResponse<ProjectResponse> updateProject(
            @CurrentUserId UUID userId,
            @PathVariable UUID projectId,
            @Valid @RequestBody UpdateProjectRequest request) {
        return ApiResponse.of(
                200,
                "Project updated",
                mapper.toResponse(
                        service.updateProject(
                                userId, projectId, request.name(), request.description())));
    }

    @DeleteMapping("/api/v1/projects/{projectId}")
    public ApiResponse<Void> archiveProject(
            @CurrentUserId UUID userId, @PathVariable UUID projectId) {
        service.archiveProject(userId, projectId);
        return ApiResponse.of(200, "Project archived", null);
    }

    @GetMapping("/api/v1/projects/{projectId}/topic-profiles")
    public ApiResponse<List<TopicProfileResponse>> listTopicProfiles(
            @CurrentUserId UUID userId, @PathVariable UUID projectId) {
        return ApiResponse.of(
                200,
                "Topic profiles retrieved",
                mapper.toTopicProfileResponses(service.listTopicProfiles(userId, projectId)));
    }

    @PostMapping("/api/v1/projects/{projectId}/topic-profiles")
    public ResponseEntity<ApiResponse<TopicProfileResponse>> createTopicProfile(
            @CurrentUserId UUID userId,
            @PathVariable UUID projectId,
            @RequestHeader("Idempotency-Key") @Pattern(regexp = "^[A-Za-z0-9._:-]{8,128}$") String idempotencyKey,
            @Valid @RequestBody CreateTopicProfileRequest request) {
        TopicProfileResponse response =
                mapper.toResponse(
                        service.createTopicProfile(
                                userId, projectId, idempotencyKey, mapper.toDraft(request)));
        return ResponseEntity.status(201)
                .body(ApiResponse.of(201, "Topic profile activated", response));
    }
}
