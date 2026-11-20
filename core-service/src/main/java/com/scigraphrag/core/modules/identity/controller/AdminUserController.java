package com.scigraphrag.core.modules.identity.controller;

import com.scigraphrag.core.common.api.ApiResponse;
import com.scigraphrag.core.common.web.CurrentUserId;
import com.scigraphrag.core.modules.identity.dto.request.UpdateUserStatusRequest;
import com.scigraphrag.core.modules.identity.dto.response.UserPageResponse;
import com.scigraphrag.core.modules.identity.dto.response.UserResponse;
import com.scigraphrag.core.modules.identity.enums.UserStatus;
import com.scigraphrag.core.modules.identity.mapper.AuthMapper;
import com.scigraphrag.core.modules.identity.service.UserAdministrationService;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/users")
@RequiredArgsConstructor
@Validated
public class AdminUserController {
    private final UserAdministrationService service;
    private final AuthMapper mapper;

    @GetMapping
    public ApiResponse<UserPageResponse> listUsers(
            @Parameter(hidden = true) @CurrentUserId UUID actorUserId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            @RequestParam(required = false) UserStatus status) {
        return ApiResponse.of(
                200,
                "Users retrieved",
                mapper.toUserPageResponse(service.listUsers(actorUserId, page, size, status)));
    }

    @PatchMapping("/{userId}/status")
    public ResponseEntity<ApiResponse<UserResponse>> updateStatus(
            @Parameter(hidden = true) @CurrentUserId UUID actorUserId,
            @PathVariable UUID userId,
            @Valid @RequestBody UpdateUserStatusRequest request) {
        UserResponse user =
                mapper.toUserResponse(
                        service.updateStatus(
                                actorUserId, userId, request.status(), request.reason()));
        return ResponseEntity.ok(ApiResponse.of(200, "Account status updated", user));
    }

    @GetMapping("/deleted")
    public ApiResponse<UserPageResponse> listDeletedUsers(
            @Parameter(hidden = true) @CurrentUserId UUID actorUserId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return ApiResponse.of(
                200,
                "Deleted users retrieved",
                mapper.toUserPageResponse(service.listDeletedUsers(actorUserId, page, size)));
    }

    @DeleteMapping("/{userId}")
    public ResponseEntity<Void> softDelete(
            @Parameter(hidden = true) @CurrentUserId UUID actorUserId, @PathVariable UUID userId) {
        service.softDelete(actorUserId, userId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{userId}/restore")
    public ResponseEntity<ApiResponse<UserResponse>> restore(
            @Parameter(hidden = true) @CurrentUserId UUID actorUserId, @PathVariable UUID userId) {
        return ResponseEntity.ok(
                ApiResponse.of(
                        200,
                        "Account restored",
                        mapper.toUserResponse(service.restore(actorUserId, userId))));
    }
}
