package com.scigraphrag.core.common.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ErrorResponse(
        int code,
        ErrorCode errorCode,
        String message,
        String path,
        Instant timestamp,
        UUID correlationId,
        List<ValidationViolation> details) {}
