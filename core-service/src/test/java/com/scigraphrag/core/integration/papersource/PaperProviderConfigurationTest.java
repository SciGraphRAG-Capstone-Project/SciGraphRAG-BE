package com.scigraphrag.core.integration.papersource;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class PaperProviderConfigurationTest {
    private final ApplicationContextRunner context =
            new ApplicationContextRunner()
                    .withUserConfiguration(PaperProviderConfiguration.class)
                    .withPropertyValues(
                            "core.paper.semantic-scholar.base-url=https://api.semanticscholar.org",
                            "core.paper.semantic-scholar.api-key=",
                            "core.paper.semantic-scholar.min-request-interval=1100ms",
                            "core.paper.arxiv.base-url=https://arxiv.org");

    @Test
    void bindsProviderEndpointsAndOptionalKeyFromConfiguration() {
        context.run(
                application -> {
                    assertThat(application).hasSingleBean(SemanticScholarPaperSourceAdapter.class);
                    assertThat(application).hasSingleBean(ArxivPdfRightsVerifier.class);
                    assertThat(application.getBean(SemanticScholarProperties.class).apiKey())
                            .isEmpty();
                });
    }

    @Test
    void rejectsMissingProviderEndpointAtStartup() {
        new ApplicationContextRunner()
                .withUserConfiguration(PaperProviderConfiguration.class)
                .withPropertyValues("core.paper.semantic-scholar.api-key=")
                .run(application -> assertThat(application).hasFailed());
    }

    @Test
    void rejectsProviderIntervalAtOrAboveQuota() {
        context.withPropertyValues("core.paper.semantic-scholar.min-request-interval=1s")
                .run(application -> assertThat(application).hasFailed());
    }
}
