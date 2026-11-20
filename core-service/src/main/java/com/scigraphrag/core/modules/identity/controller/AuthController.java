package com.scigraphrag.core.modules.identity.controller;

import com.scigraphrag.core.common.api.ApiResponse;
import com.scigraphrag.core.common.web.CurrentUserId;
import com.scigraphrag.core.modules.identity.dto.request.ConfirmOtpRequest;
import com.scigraphrag.core.modules.identity.dto.request.GoogleLoginRequest;
import com.scigraphrag.core.modules.identity.dto.request.LoginRequest;
import com.scigraphrag.core.modules.identity.dto.request.PasswordChangeRequest;
import com.scigraphrag.core.modules.identity.dto.request.PasswordResetConfirmRequest;
import com.scigraphrag.core.modules.identity.dto.request.RegisterRequest;
import com.scigraphrag.core.modules.identity.dto.request.ResendOtpRequest;
import com.scigraphrag.core.modules.identity.dto.response.OtpChallengeResponse;
import com.scigraphrag.core.modules.identity.dto.response.TokenResponse;
import com.scigraphrag.core.modules.identity.dto.response.UserResponse;
import com.scigraphrag.core.modules.identity.mapper.AuthMapper;
import com.scigraphrag.core.modules.identity.service.AuthApplicationService;
import com.scigraphrag.core.modules.identity.service.AuthApplicationService.OtpChallenge;
import com.scigraphrag.core.modules.identity.service.GoogleIdentityLinkingService;
import com.scigraphrag.core.modules.identity.web.AuthCookieFactory;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController {
    private final AuthApplicationService service;
    private final GoogleIdentityLinkingService googleLinking;
    private final AuthMapper mapper;
    private final AuthCookieFactory cookies;

    @PostMapping("/register")
    public ResponseEntity<ApiResponse<OtpChallengeResponse>> register(
            @Valid @RequestBody RegisterRequest request) {
        OtpChallenge challenge =
                service.register(request.email(), request.password(), request.displayName());
        return ResponseEntity.status(201)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(
                        ApiResponse.of(
                                201,
                                "Verification challenge created",
                                mapper.toOtpChallengeResponse(challenge)));
    }

    @PostMapping("/email-verifications/confirm")
    public ResponseEntity<ApiResponse<UserResponse>> confirm(
            @Valid @RequestBody ConfirmOtpRequest request) {
        UserResponse user = mapper.toUserResponse(service.confirm(request.email(), request.otp()));
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(ApiResponse.of(200, "Email verified", user));
    }

    @PostMapping("/email-verifications/resend")
    public ResponseEntity<ApiResponse<OtpChallengeResponse>> resend(
            @Valid @RequestBody ResendOtpRequest request) {
        OtpChallenge challenge = service.resend(request.email());
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(
                        ApiResponse.of(
                                200,
                                "Verification request accepted",
                                mapper.toOtpChallengeResponse(challenge)));
    }

    @PostMapping("/login")
    public ResponseEntity<ApiResponse<TokenResponse>> login(
            @Valid @RequestBody LoginRequest request, HttpServletRequest http) {
        AuthApplicationService.Session session =
                service.login(request.email(), request.password(), http.getRemoteAddr());
        return withCookie(session);
    }

    @PostMapping("/password-reset/request")
    public ResponseEntity<ApiResponse<Void>> requestPasswordReset(
            @Valid @RequestBody ResendOtpRequest request) {
        service.requestPasswordReset(request.email());
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(ApiResponse.of(200, "Password reset request accepted", null));
    }

    @PostMapping("/password-reset/confirm")
    public ResponseEntity<ApiResponse<Void>> confirmPasswordReset(
            @Valid @RequestBody PasswordResetConfirmRequest request) {
        service.confirmPasswordReset(request.email(), request.otp(), request.newPassword());
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header(HttpHeaders.SET_COOKIE, cookies.clear().toString())
                .body(ApiResponse.of(200, "Password reset", null));
    }

    @PostMapping("/password/change")
    public ResponseEntity<ApiResponse<Void>> changePassword(
            @Parameter(hidden = true) @CurrentUserId UUID userId,
            @Valid @RequestBody PasswordChangeRequest request) {
        service.changePassword(userId, request.currentPassword(), request.newPassword());
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header(HttpHeaders.SET_COOKIE, cookies.clear().toString())
                .body(ApiResponse.of(200, "Password changed", null));
    }

    @PostMapping("/google")
    public ResponseEntity<ApiResponse<TokenResponse>> google(
            @Valid @RequestBody GoogleLoginRequest request) {
        return withCookie(service.google(request.idToken()));
    }

    @PostMapping("/google/link")
    public ResponseEntity<ApiResponse<UserResponse>> linkGoogle(
            @Parameter(hidden = true) @CurrentUserId UUID userId,
            @Valid @RequestBody GoogleLoginRequest request) {
        UserResponse user = mapper.toUserResponse(googleLinking.link(userId, request.idToken()));
        return ResponseEntity.ok(ApiResponse.of(200, "Google identity linked", user));
    }

    @PostMapping("/token/refresh")
    public ResponseEntity<ApiResponse<TokenResponse>> refresh(
            @CookieValue(name = "${core.auth.refresh-cookie-name}", required = false) String token,
            HttpServletRequest request) {
        return withCookie(service.refresh(token, request.getRemoteAddr()));
    }

    @PostMapping("/logout")
    public ResponseEntity<ApiResponse<Void>> logout(
            @CookieValue(name = "${core.auth.refresh-cookie-name}", required = false) String token,
            HttpServletRequest request) {
        service.logout(token);
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header(HttpHeaders.SET_COOKIE, cookies.clear().toString())
                .body(ApiResponse.of(200, "Logged out", null));
    }

    @PostMapping("/logout-all")
    public ResponseEntity<ApiResponse<Void>> logoutAll(
            @Parameter(hidden = true) @CurrentUserId UUID userId,
            @CookieValue(name = "${core.auth.refresh-cookie-name}", required = false)
                    String token) {
        service.logoutAll(userId, token);
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header(HttpHeaders.SET_COOKIE, cookies.clear().toString())
                .body(ApiResponse.of(200, "All sessions logged out", null));
    }

    private ResponseEntity<ApiResponse<TokenResponse>> withCookie(
            AuthApplicationService.Session session) {
        TokenResponse body = mapper.toTokenResponse(session);
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header(HttpHeaders.PRAGMA, "no-cache")
                .header(HttpHeaders.SET_COOKIE, cookies.create(session.refreshToken()).toString())
                .body(ApiResponse.of(200, "Authenticated", body));
    }
}
