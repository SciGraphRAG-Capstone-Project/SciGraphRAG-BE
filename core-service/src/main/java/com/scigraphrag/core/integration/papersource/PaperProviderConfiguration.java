package com.scigraphrag.core.integration.papersource;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({SemanticScholarProperties.class, ArxivProperties.class})
public class PaperProviderConfiguration {
    @Bean
    SemanticScholarPaperSourceAdapter semanticScholarPaperSourceAdapter(
            SemanticScholarProperties properties) {
        return new SemanticScholarPaperSourceAdapter(
                properties.baseUrl(), properties.apiKey(), properties.minRequestInterval());
    }

    @Bean
    ArxivPdfRightsVerifier arxivPdfRightsVerifier(ArxivProperties properties) {
        return new ArxivPdfRightsVerifier(properties.baseUrl());
    }
}
