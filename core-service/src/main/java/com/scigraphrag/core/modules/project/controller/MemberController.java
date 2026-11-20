package com.scigraphrag.core.modules.project.controller;

import com.scigraphrag.core.common.api.ApiResponse;
import com.scigraphrag.core.common.web.CurrentUserId;
import com.scigraphrag.core.modules.authorization.service.ProjectPermissionService;
import com.scigraphrag.core.modules.project.dto.request.ReplacePermissionOverridesRequest;
import com.scigraphrag.core.modules.project.dto.request.UpdateMemberRoleRequest;
import com.scigraphrag.core.modules.project.dto.response.MemberPageResponse;
import com.scigraphrag.core.modules.project.dto.response.PermissionDefinitionResponse;
import com.scigraphrag.core.modules.project.dto.response.ProjectMembershipResponse;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import com.scigraphrag.core.modules.project.mapper.ProjectMapper;
import com.scigraphrag.core.modules.project.service.MemberService;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

@RestController
@Validated
@RequiredArgsConstructor
@RequestMapping("/api/v1/projects/{projectId}")
public class MemberController {
    private final MemberService service;
    private final ProjectMapper mapper;

    @GetMapping("/members")
    public ApiResponse<MemberPageResponse> list(
            @Parameter(hidden = true) @CurrentUserId UUID userId,
            @PathVariable UUID projectId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return ApiResponse.of(
                200,
                "Project members retrieved",
                mapper.toResponse(service.list(userId, projectId, page, size)));
    }

    @GetMapping("/permissions")
    public ApiResponse<List<PermissionDefinitionResponse>> permissionCatalog(
            @Parameter(hidden = true) @CurrentUserId UUID userId, @PathVariable UUID projectId) {
        return ApiResponse.of(
                200,
                "Project permission catalog retrieved",
                mapper.toPermissionResponses(service.permissionCatalog(userId, projectId)));
    }

    @PatchMapping("/members/{memberId}")
    public ApiResponse<ProjectMembershipResponse> changeRole(
            @Parameter(hidden = true) @CurrentUserId UUID userId,
            @PathVariable UUID projectId,
            @PathVariable UUID memberId,
            @Valid @RequestBody UpdateMemberRoleRequest request) {
        return ApiResponse.of(
                200,
                "Project member role updated",
                mapper.toResponse(
                        service.changeRole(
                                userId,
                                projectId,
                                memberId,
                                ProjectRole.valueOf(request.role().name()))));
    }

    @PutMapping("/members/{memberId}/permission-overrides")
    public ApiResponse<ProjectMembershipResponse> replaceOverrides(
            @Parameter(hidden = true) @CurrentUserId UUID userId,
            @PathVariable UUID projectId,
            @PathVariable UUID memberId,
            @Valid @RequestBody ReplacePermissionOverridesRequest request) {
        List<ProjectPermissionService.OverrideDraft> overrides =
                request.overrides().stream()
                        .map(
                                value ->
                                        new ProjectPermissionService.OverrideDraft(
                                                value.permissionCode(),
                                                value.effect(),
                                                value.reason()))
                        .toList();
        return ApiResponse.of(
                200,
                "Project member permission overrides replaced",
                mapper.toResponse(
                        service.replaceOverrides(userId, projectId, memberId, overrides)));
    }

    @DeleteMapping("/members/{memberId}")
    public ApiResponse<Void> remove(
            @Parameter(hidden = true) @CurrentUserId UUID userId,
            @PathVariable UUID projectId,
            @PathVariable UUID memberId) {
        service.remove(userId, projectId, memberId);
        return ApiResponse.of(200, "Project member removed", null);
    }

    @DeleteMapping("/members/me")
    public ApiResponse<Void> leave(
            @Parameter(hidden = true) @CurrentUserId UUID userId, @PathVariable UUID projectId) {
        service.leave(userId, projectId);
        return ApiResponse.of(200, "Project membership left", null);
    }
}
