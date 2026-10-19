package com.scigraphrag.core.common.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

class ApiResponseContractTest {

    private final ObjectMapper objectMapper = JsonMapper.builder().findAndAddModules().build();

    @Test
    void serializesSuccessEnvelopeAndOmitsNullData() throws Exception {
        JsonNode json =
                objectMapper.readTree(
                        objectMapper.writeValueAsBytes(ApiResponse.of(200, "Success", null)));

        assertThat(json.path("code").asInt()).isEqualTo(200);
        assertThat(json.path("message").stringValue()).isEqualTo("Success");
        assertThat(json.has("data")).isFalse();
    }

    @Test
    void serializesErrorEnvelopeWithStableContractFields() throws Exception {
        UUID correlationId = UUID.fromString("9f49f48d-41db-4b8b-a89a-c6ec0fbe7a82");
        ErrorResponse response =
                new ErrorResponse(
                        422,
                        ErrorCode.VALIDATION_ERROR,
                        "Request validation failed",
                        "/api/v1/example",
                        Instant.parse("2026-10-18T00:00:00Z"),
                        correlationId,
                        List.of(new ValidationViolation("name", "must not be blank")));

        JsonNode json = objectMapper.readTree(objectMapper.writeValueAsBytes(response));

        assertThat(json.path("errorCode").stringValue()).isEqualTo("VALIDATION_ERROR");
        assertThat(json.path("correlationId").stringValue()).isEqualTo(correlationId.toString());
        assertThat(json.path("details").get(0).path("field").stringValue()).isEqualTo("name");
        assertThat(json.has("stackTrace")).isFalse();
    }
}
