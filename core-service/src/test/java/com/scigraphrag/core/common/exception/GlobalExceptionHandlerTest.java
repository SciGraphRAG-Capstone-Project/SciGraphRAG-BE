package com.scigraphrag.core.common.exception;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.web.CorrelationIdFilter;
import com.scigraphrag.core.modules.identity.security.CredentialAuthenticationException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.resource.NoResourceFoundException;

class GlobalExceptionHandlerTest {

    private static final Instant NOW = Instant.parse("2026-10-18T00:00:00Z");
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        mockMvc =
                MockMvcBuilders.standaloneSetup(new FailingController())
                        .setControllerAdvice(new GlobalExceptionHandler(clock))
                        .addFilter(new CorrelationIdFilter())
                        .build();
    }

    @Test
    void mapsTypedApiExceptionWithoutLeakingInternals() throws Exception {
        mockMvc.perform(get("/test/missing"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404))
                .andExpect(jsonPath("$.errorCode").value("RESOURCE_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("Resource was not found"))
                .andExpect(jsonPath("$.timestamp").value(NOW.toString()))
                .andExpect(jsonPath("$.path").value("/test/missing"))
                .andExpect(jsonPath("$.stackTrace").doesNotExist())
                .andExpect(header().exists(CorrelationIdFilter.CORRELATION_ID_HEADER));
    }

    @Test
    void mapsStaticFallbackToControlledNotFound() throws Exception {
        mockMvc.perform(get("/test/static-fallback"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("RESOURCE_NOT_FOUND"))
                .andExpect(jsonPath("$.path").value("/test/static-fallback"));
    }

    @Test
    void mapsBeanValidationToContractViolationsWithoutRejectedValue() throws Exception {
        mockMvc.perform(
                        post("/test/validate")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"name\":\"\"}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.errorCode").value("VALIDATION_ERROR"))
                .andExpect(
                        jsonPath("$.message").value("Validation failed: name: must not be blank"))
                .andExpect(jsonPath("$.details[0].field").value("name"))
                .andExpect(jsonPath("$.details[0].reason").value("must not be blank"))
                .andExpect(jsonPath("$.details[0].rejectedValue").doesNotExist());
    }

    @Test
    void mapsUnreadableJsonToMalformedRequest() throws Exception {
        mockMvc.perform(
                        post("/test/validate")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{not-json}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errorCode").value("MALFORMED_REQUEST"))
                .andExpect(
                        jsonPath("$.message")
                                .value("Request body is malformed or contains invalid JSON"));
    }

    @Test
    void mapsLocalCredentialFailureToUserFriendlySafeMessage() throws Exception {
        mockMvc.perform(get("/test/login"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.errorCode").value("INVALID_CREDENTIALS"))
                .andExpect(jsonPath("$.message").value("Email or password is incorrect"));
    }

    @RestController
    @RequestMapping("/test")
    static class FailingController {

        @GetMapping("/static-fallback")
        void staticFallback() throws NoResourceFoundException {
            throw new NoResourceFoundException(
                    HttpMethod.GET, "/test/static-fallback", "No static resource");
        }

        @GetMapping("/missing")
        void missing() {
            throw new ApiException(
                    HttpStatus.NOT_FOUND, ErrorCode.RESOURCE_NOT_FOUND, "Resource was not found");
        }

        @PostMapping("/validate")
        void validate(@Valid @RequestBody TestRequest request) {}

        @GetMapping("/login")
        void login() {
            throw new CredentialAuthenticationException();
        }
    }

    record TestRequest(@NotBlank String name) {}
}
