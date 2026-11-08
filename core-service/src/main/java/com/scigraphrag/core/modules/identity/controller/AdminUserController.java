package com.scigraphrag.core.modules.identity.controller;

import com.scigraphrag.core.common.api.ApiResponse;
import com.scigraphrag.core.common.web.CurrentUserId;
import com.scigraphrag.core.modules.identity.dto.request.UpdateUserStatusRequest;
import com.scigraphrag.core.modules.identity.dto.response.UserResponse;
import com.scigraphrag.core.modules.identity.mapper.AuthMapper;
import com.scigraphrag.core.modules.identity.service.UserAdministrationService;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/users")
@RequiredArgsConstructor
public class AdminUserController {
    private final UserAdministrationService service;
    private final AuthMapper mapper;

    @PatchMapping("/{userId}/status")
    public ResponseEntity<ApiResponse<UserResponse>> updateStatus(
            @CurrentUserId UUID actorUserId,
            @PathVariable UUID userId,
            @Valid @RequestBody UpdateUserStatusRequest request) {
        UserResponse user =
                mapper.toUserResponse(
                        service.updateStatus(
                                actorUserId, userId, request.status(), request.reason()));
        return ResponseEntity.ok(ApiResponse.of(200, "Account status updated", user));
    }

    @DeleteMapping("/{userId}")
    public ResponseEntity<Void> softDelete(
            @CurrentUserId UUID actorUserId, @PathVariable UUID userId) {
        service.softDelete(actorUserId, userId);
        return ResponseEntity.noContent().build();
    }
}
