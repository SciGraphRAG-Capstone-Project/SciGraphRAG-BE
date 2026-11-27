package com.scigraphrag.core.integration.ai.config;

import feign.Request;
import feign.RequestInterceptor;
import feign.codec.ErrorDecoder;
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
        return (methodKey, response) -> new AiApiClientException(response.status(), methodKey);
    }
}
