package com.scigraphrag.core.config.security;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.api.ErrorResponse;
import com.scigraphrag.core.common.web.CorrelationIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
@RequiredArgsConstructor
public final class SecurityErrorWriter {
    private final ObjectMapper mapper;
    private final Clock clock;

    public void write(
            HttpServletRequest request,
            HttpServletResponse response,
            int status,
            ErrorCode errorCode,
            String message)
            throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setHeader("Cache-Control", "no-store");
        Object value = request.getAttribute(CorrelationIdFilter.CORRELATION_ID_ATTRIBUTE);
        UUID correlationId = value instanceof UUID id ? id : null;
        mapper.writeValue(
                response.getOutputStream(),
                new ErrorResponse(
                        status,
                        errorCode,
                        message,
                        request.getRequestURI(),
                        Instant.now(clock),
                        correlationId,
                        null));
    }
}
