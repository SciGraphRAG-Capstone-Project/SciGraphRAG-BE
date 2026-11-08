package com.scigraphrag.core.common.exception;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.api.ErrorResponse;
import com.scigraphrag.core.common.api.ValidationViolation;
import com.scigraphrag.core.common.web.CorrelationIdFilter;
import com.scigraphrag.core.modules.identity.google.GoogleIdentityVerifier;
import com.scigraphrag.core.modules.identity.refresh.RefreshSessionService;
import com.scigraphrag.core.modules.identity.security.CredentialAuthenticationException;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
@RequiredArgsConstructor
public class GlobalExceptionHandler {

    private static final Logger LOGGER = LoggerFactory.getLogger(GlobalExceptionHandler.class);
    private static final String GENERIC_VALIDATION_MESSAGE = "Request validation failed";
    private static final String GENERIC_MALFORMED_MESSAGE = "Request body is malformed";
    private static final String GENERIC_INTERNAL_MESSAGE = "An unexpected error occurred";

    private final Clock clock;

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ErrorResponse> handleApiException(
            ApiException exception, HttpServletRequest request) {
        return response(
                exception.status(), exception.errorCode(), exception.getMessage(), request, null);
    }

    @ExceptionHandler({
        CredentialAuthenticationException.class,
        GoogleIdentityVerifier.InvalidGoogleIdentityException.class,
        RefreshSessionService.InvalidRefreshTokenException.class
    })
    ResponseEntity<ErrorResponse> handleInvalidCredential(
            RuntimeException exception, HttpServletRequest request) {
        String message =
                exception instanceof CredentialAuthenticationException
                        ? "Username or password is incorrect"
                        : "Invalid credentials";
        return response(
                HttpStatus.UNAUTHORIZED, ErrorCode.INVALID_CREDENTIALS, message, request, null);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ErrorResponse> handleValidation(
            MethodArgumentNotValidException exception, HttpServletRequest request) {
        List<ValidationViolation> details =
                exception.getBindingResult().getFieldErrors().stream()
                        .map(this::toViolation)
                        .toList();
        return response(
                HttpStatus.UNPROCESSABLE_CONTENT,
                ErrorCode.VALIDATION_ERROR,
                validationMessage(details),
                request,
                details);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ErrorResponse> handleMalformedRequest(
            HttpMessageNotReadableException exception, HttpServletRequest request) {
        return response(
                HttpStatus.BAD_REQUEST,
                ErrorCode.MALFORMED_REQUEST,
                GENERIC_MALFORMED_MESSAGE,
                request,
                null);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ErrorResponse> handleUnexpected(
            Exception exception, HttpServletRequest request) {
        UUID correlationId = correlationId(request);
        LOGGER.error("Unhandled request failure correlationId={}", correlationId, exception);
        return response(
                HttpStatus.INTERNAL_SERVER_ERROR,
                ErrorCode.INTERNAL_ERROR,
                GENERIC_INTERNAL_MESSAGE,
                request,
                null);
    }

    private ValidationViolation toViolation(FieldError error) {
        String reason =
                error.getDefaultMessage() == null
                        ? GENERIC_VALIDATION_MESSAGE
                        : error.getDefaultMessage();
        return new ValidationViolation(error.getField(), reason);
    }

    private String validationMessage(List<ValidationViolation> details) {
        if (details.isEmpty()) {
            return GENERIC_VALIDATION_MESSAGE;
        }
        return details.stream()
                .map(violation -> violation.field() + ": " + violation.reason())
                .collect(Collectors.joining("; ", "Validation failed: ", ""));
    }

    private ResponseEntity<ErrorResponse> response(
            HttpStatus status,
            ErrorCode errorCode,
            String message,
            HttpServletRequest request,
            List<ValidationViolation> details) {
        ErrorResponse body =
                new ErrorResponse(
                        status.value(),
                        errorCode,
                        message,
                        request.getRequestURI(),
                        Instant.now(clock),
                        correlationId(request),
                        details);
        return ResponseEntity.status(status).body(body);
    }

    private UUID correlationId(HttpServletRequest request) {
        Object value = request.getAttribute(CorrelationIdFilter.CORRELATION_ID_ATTRIBUTE);
        return value instanceof UUID id ? id : null;
    }
}
