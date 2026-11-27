package com.scigraphrag.core.integration.ai.config;

import static org.assertj.core.api.Assertions.assertThat;

import feign.RequestTemplate;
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
}
