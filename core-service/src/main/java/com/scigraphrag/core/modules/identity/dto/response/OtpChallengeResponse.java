package com.scigraphrag.core.modules.identity.dto.response;

import java.time.Instant;
import java.util.UUID;

public record OtpChallengeResponse(
        UUID challengeId,
        String emailMasked,
        String purpose,
        Instant expiresAt,
        Instant resendAvailableAt) {}
