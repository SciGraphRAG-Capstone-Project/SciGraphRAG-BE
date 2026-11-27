package com.scigraphrag.core.integration.ai.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.scigraphrag.core.integration.ai.dto.AiGraphDtos.Envelope;
import feign.RequestTemplate;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AiApiFeignConfigurationTest {
    private final AiApiFeignConfiguration configuration = new AiApiFeignConfiguration();

    @Test
    void sendsConfiguredLocalServiceIdentityWithoutLeakingItIntoPayload() {
        var properties =
                new AiApiProperties("http://ai-api:8000", "test-service-token", 1000, 5000);
        RequestTemplate template = new RequestTemplate();

        configuration.aiApiServiceIdentity(properties).apply(template);

        assertThat(template.headers().get("X-Service-Token"))
                .containsExactlyElementsOf(List.of("test-service-token"));
        assertThat(template.body()).isNull();
    }

    @Test
    void mapsProviderHttpStatusWithoutReturningFabricatedData() {
        var error =
                configuration
                        .aiApiErrorDecoder()
                        .decode(
                                "AiGraphClient#qa",
                                feign.Response.builder()
                                        .status(503)
                                        .reason("unavailable")
                                        .request(
                                                feign.Request.create(
                                                        feign.Request.HttpMethod.POST,
                                                        "/internal/v1/graph/qa",
                                                        Map.of(),
                                                        null,
                                                        java.nio.charset.StandardCharsets.UTF_8,
                                                        null))
                                        .build());

        assertThat(error)
                .isInstanceOfSatisfying(
                        AiApiClientException.class,
                        failure -> assertThat(failure.status()).isEqualTo(503));
    }

    @Test
    void decodesAiEnvelopeWithJacksonTwoJsonNode() throws Exception {
        var request =
                feign.Request.create(
                        feign.Request.HttpMethod.POST,
                        "/internal/v1/graph/query",
                        Map.of(),
                        null,
                        StandardCharsets.UTF_8,
                        null);
        var response =
                feign.Response.builder()
                        .status(200)
                        .reason("OK")
                        .request(request)
                        .headers(Map.of("Content-Type", List.of("application/json")))
                        .body(
                                "{\"code\":200,\"message\":\"ok\",\"data\":{"
                                        + "\"buildId\":\"f5e7b287-014d-4e8f-9345-1d36aab6fff8\","
                                        + "\"nodes\":[],\"edges\":[],\"truncated\":false}}",
                                StandardCharsets.UTF_8)
                        .build();

        Envelope envelope =
                (Envelope) configuration.aiApiDecoder().decode(response, Envelope.class);

        assertThat(envelope.code()).isEqualTo(200);
        assertThat(envelope.data().path("nodes").isArray()).isTrue();
        assertThat(envelope.data().path("truncated").asBoolean()).isFalse();
    }
}
