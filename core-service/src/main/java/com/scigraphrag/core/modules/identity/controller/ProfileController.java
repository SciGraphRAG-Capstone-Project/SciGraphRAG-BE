package com.scigraphrag.core.modules.identity.controller;

import com.scigraphrag.core.common.api.ApiResponse;
import com.scigraphrag.core.common.web.CurrentUserId;
import com.scigraphrag.core.modules.identity.dto.request.UpdateProfileRequest;
import com.scigraphrag.core.modules.identity.dto.response.UserResponse;
import com.scigraphrag.core.modules.identity.mapper.AuthMapper;
import com.scigraphrag.core.modules.identity.service.ProfileService;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/users/me")
@RequiredArgsConstructor
public class ProfileController {
    private final ProfileService service;
    private final AuthMapper mapper;

    @GetMapping
    public ApiResponse<UserResponse> get(@Parameter(hidden = true) @CurrentUserId UUID userId) {
        return ApiResponse.of(
                200, "Profile retrieved", mapper.toUserResponse(service.getProfile(userId)));
    }

    @PatchMapping
    public ApiResponse<UserResponse> update(
            @Parameter(hidden = true) @CurrentUserId UUID userId,
            @Valid @RequestBody UpdateProfileRequest request) {
        return ApiResponse.of(
                200,
                "Profile updated",
                mapper.toUserResponse(service.updateProfile(userId, request.displayName())));
    }
}
