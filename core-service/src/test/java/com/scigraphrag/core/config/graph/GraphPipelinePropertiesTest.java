package com.scigraphrag.core.config.graph;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class GraphPipelinePropertiesTest {
    @Test
    void requiresExactExternalProviderAndModelPins() {
        var properties =
                new GraphPipelineProperties(
                        "research-v1",
                        "llm-api",
                        "llm-model",
                        "2026-11-26",
                        "low",
                        2048,
                        "embedding-api",
                        "bge-model",
                        "2026-11-26",
                        768,
                        true,
                        "cosine",
                        "cls",
                        512);

        assertThat(properties.resolveConfigId(null)).isEqualTo("research-v1");
        assertThat(properties.resolveConfigId("research-v1")).isEqualTo("research-v1");
        assertThat(properties.pins())
                .containsEntry("llm.provider", "llm-api")
                .containsEntry("llm.reasoningEffort", "low")
                .containsEntry("llm.maxOutputTokens", "2048")
                .containsEntry("embedding.model", "bge-model")
                .containsEntry("embedding.dimensions", "768")
                .containsEntry("embedding.normalized", "true")
                .containsEntry("embedding.metric", "cosine")
                .containsEntry("embedding.pooling", "cls")
                .containsEntry("embedding.maxInputTokens", "512");
        assertThatThrownBy(() -> properties.resolveConfigId("different"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void failsClosedWhenARevisionIsMissing() {
        var properties =
                new GraphPipelineProperties(
                        "research-v1",
                        "llm-api",
                        "llm-model",
                        "",
                        "low",
                        2048,
                        "embed",
                        "bge",
                        "v1",
                        768,
                        true,
                        "cosine",
                        "cls",
                        512);
        assertThatThrownBy(properties::pins).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void failsClosedWhenEmbeddingCompatibilityIsMissing() {
        var properties =
                new GraphPipelineProperties(
                        "research-v1",
                        "llm-api",
                        "llm-model",
                        "v1",
                        "low",
                        2048,
                        "embed",
                        "bge",
                        "v1",
                        null,
                        true,
                        "cosine",
                        "cls",
                        512);

        assertThatThrownBy(properties::pins).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void rejectsEmbeddingCompatibilityThatCannotShareThePinnedIndex() {
        var properties =
                new GraphPipelineProperties(
                        "research-v1",
                        "llm-api",
                        "llm-model",
                        "v1",
                        "low",
                        2048,
                        "embed",
                        "bge",
                        "v1",
                        768,
                        true,
                        "euclidean",
                        "cls",
                        512);

        assertThatThrownBy(properties::pins)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("cosine");
    }

    @Test
    void rejectsMissingDefaultAndInvalidRequestedConfigurations() {
        var missing = properties(null, "cosine", "mean", 768, true, 2048);
        assertThatThrownBy(() -> missing.resolveConfigId(null))
                .isInstanceOf(IllegalStateException.class);
        assertThat(missing.resolveConfigId("explicit-v1")).isEqualTo("explicit-v1");
        assertThatThrownBy(
                        () ->
                                properties("approved-v1", "cosine", "mean", 768, true, 2048)
                                        .resolveConfigId("other-v1"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void acceptsMeanPoolingAndRejectsMissingProviderPins() {
        assertThat(properties("approved-v1", "COSINE", "mean", 768, false, 2048).pins())
                .containsEntry("embedding.pooling", "mean")
                .containsEntry("embedding.normalized", "false");
        assertThatThrownBy(
                        () -> properties("approved-v1", "cosine", "mean", 768, null, 2048).pins())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not pinned");
        assertThatThrownBy(() -> properties("approved-v1", "cosine", "mean", 768, true, 0).pins())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not pinned");
    }

    @Test
    void rejectsUnsupportedEmbeddingPooling() {
        assertThatThrownBy(
                        () ->
                                properties("approved-v1", "cosine", "average", 768, true, 2048)
                                        .pins())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("pooling");
    }

    private static GraphPipelineProperties properties(
            String config,
            String metric,
            String pooling,
            Integer dimensions,
            Boolean normalized,
            Integer outputTokens) {
        return new GraphPipelineProperties(
                config,
                "llm-api",
                "model",
                "v1",
                "low",
                outputTokens,
                "embedding-api",
                "model",
                "v1",
                dimensions,
                normalized,
                metric,
                pooling,
                512);
    }
}
