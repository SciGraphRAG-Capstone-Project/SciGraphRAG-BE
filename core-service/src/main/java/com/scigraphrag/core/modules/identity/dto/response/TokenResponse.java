package com.scigraphrag.core.modules.identity.dto.response;

import java.time.Instant;

public record TokenResponse(
        String tokenType,
        String accessToken,
        long expiresInSeconds,
        Instant refreshExpiresAt,
        UserResponse user) {}
