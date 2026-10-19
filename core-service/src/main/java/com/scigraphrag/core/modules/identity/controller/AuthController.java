package com.scigraphrag.core.modules.identity.controller;

import com.scigraphrag.core.common.api.ApiResponse;
import com.scigraphrag.core.modules.identity.dto.request.ConfirmOtpRequest;
import com.scigraphrag.core.modules.identity.dto.request.GoogleLoginRequest;
import com.scigraphrag.core.modules.identity.dto.request.LoginRequest;
import com.scigraphrag.core.modules.identity.dto.request.RegisterRequest;
import com.scigraphrag.core.modules.identity.dto.request.ResendOtpRequest;
import com.scigraphrag.core.modules.identity.dto.response.TokenResponse;
import com.scigraphrag.core.modules.identity.google.GoogleIdentityVerifier;
import com.scigraphrag.core.modules.identity.mapper.AuthMapper;
import com.scigraphrag.core.modules.identity.security.TrustedOriginValidator;
import com.scigraphrag.core.modules.identity.service.AuthApplicationService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("prod")
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController {
    private final AuthApplicationService service;
    private final TrustedOriginValidator origins;
    private final GoogleIdentityVerifier google;
    private final AuthMapper mapper;

    @PostMapping("/register")
    public ResponseEntity<ApiResponse<Void>> register(@Valid @RequestBody RegisterRequest request) {
        service.register(request.email(), request.password(), request.displayName());
        return ResponseEntity.accepted()
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(ApiResponse.of(202, "Registration accepted", null));
    }

    @PostMapping("/email-verifications/confirm")
    public ResponseEntity<ApiResponse<Void>> confirm(
            @Valid @RequestBody ConfirmOtpRequest request) {
        service.confirm(request.email(), request.otp());
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(ApiResponse.of(200, "Email verified", null));
    }

    @PostMapping("/email-verifications/resend")
    public ResponseEntity<ApiResponse<Void>> resend(@Valid @RequestBody ResendOtpRequest request) {
        service.resend(request.email());
        return ResponseEntity.accepted()
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(ApiResponse.of(202, "Verification request accepted", null));
    }

    @PostMapping("/login")
    public ResponseEntity<ApiResponse<TokenResponse>> login(
            @Valid @RequestBody LoginRequest request, HttpServletRequest http) {
        AuthApplicationService.Session session =
                service.login(request.email(), request.password(), http.getRemoteAddr());
        return withCookie(session);
    }

    @PostMapping("/google")
    public ResponseEntity<ApiResponse<TokenResponse>> google(
            @Valid @RequestBody GoogleLoginRequest request) {
        return withCookie(service.google(google.verify(request.idToken())));
    }

    @PostMapping("/token/refresh")
    public ResponseEntity<ApiResponse<TokenResponse>> refresh(
            @CookieValue(name = "__Host-scigraph-refresh", required = false) String token,
            HttpServletRequest request) {
        requireOrigin(request);
        return withCookie(service.refresh(token));
    }

    @PostMapping("/logout")
    public ResponseEntity<ApiResponse<Void>> logout(
            @CookieValue(name = "__Host-scigraph-refresh", required = false) String token,
            HttpServletRequest request) {
        requireOrigin(request);
        service.logout(token);
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, serviceCookieClear())
                .build();
    }

    private ResponseEntity<ApiResponse<TokenResponse>> withCookie(
            AuthApplicationService.Session session) {
        var access = session.access();
        TokenResponse body = mapper.toTokenResponse(access);
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header(HttpHeaders.PRAGMA, "no-cache")
                .header(HttpHeaders.SET_COOKIE, session.refresh().cookie().toString())
                .body(ApiResponse.of(200, "Authenticated", body));
    }

    private String serviceCookieClear() {
        return ResponseCookie.from("__Host-scigraph-refresh", "")
                .httpOnly(true)
                .secure(true)
                .sameSite("Strict")
                .path("/api/v1/auth")
                .maxAge(0)
                .build()
                .toString();
    }

    private void requireOrigin(HttpServletRequest request) {
        if (!origins.isTrusted(request.getHeader("Origin"), request.getHeader("Referer")))
            throw new com.scigraphrag.core.common.exception.ApiException(
                    org.springframework.http.HttpStatus.FORBIDDEN,
                    com.scigraphrag.core.common.api.ErrorCode.CSRF_VALIDATION_FAILED,
                    "Request origin is not trusted");
    }
}
