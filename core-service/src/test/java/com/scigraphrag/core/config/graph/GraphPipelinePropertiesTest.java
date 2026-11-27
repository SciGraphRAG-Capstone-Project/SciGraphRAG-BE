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
}
