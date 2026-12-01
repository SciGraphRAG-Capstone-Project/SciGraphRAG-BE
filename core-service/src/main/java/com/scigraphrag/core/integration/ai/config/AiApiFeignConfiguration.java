package com.scigraphrag.core.integration.ai.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import feign.Request;
import feign.RequestInterceptor;
import feign.codec.Decoder;
import feign.codec.ErrorDecoder;
import feign.jackson.JacksonDecoder;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AiApiProperties.class)
public class AiApiFeignConfiguration {
    @Bean
    Request.Options aiApiRequestOptions(AiApiProperties properties) {
        return new Request.Options(
                properties.connectTimeoutMillis(),
                TimeUnit.MILLISECONDS,
                properties.readTimeoutMillis(),
                TimeUnit.MILLISECONDS,
                false);
    }

    @Bean
    RequestInterceptor aiApiServiceIdentity(AiApiProperties properties) {
        return template -> template.header("X-Service-Token", properties.serviceToken());
    }

    @Bean
    ErrorDecoder aiApiErrorDecoder() {
        return (methodKey, response) -> {
            String errorCode = null;
            if (response.body() != null) {
                try {
                    var body = response.body().asInputStream().readNBytes(2048);
                    var code = new ObjectMapper().readTree(body).path("errorCode");
                    if (code.isTextual()) errorCode = code.asText();
                } catch (IOException ignored) {
                    // Keep the upstream status when no structured error is available.
                }
            }
            return new AiApiClientException(response.status(), methodKey, errorCode);
        };
    }

    @Bean
    Decoder aiApiDecoder() {
        return new JacksonDecoder(new ObjectMapper());
    }
}
