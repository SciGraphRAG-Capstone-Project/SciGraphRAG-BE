package com.scigraphrag.core.config.graph;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "core.graph.pipeline")
public record GraphPipelineProperties(
        String defaultConfigId,
        String llmProvider,
        String llmModel,
        String llmRevision,
        String llmReasoningEffort,
        Integer llmMaxOutputTokens,
        String embeddingProvider,
        String embeddingModel,
        String embeddingRevision,
        Integer embeddingDimensions,
        Boolean embeddingNormalized,
        String embeddingMetric,
        String embeddingPooling,
        Integer embeddingMaxInputTokens) {
    public String resolveConfigId(String requested) {
        String selected = requested == null || requested.isBlank() ? defaultConfigId : requested;
        if (blank(selected) || (!blank(defaultConfigId) && !defaultConfigId.equals(selected))) {
            throw new IllegalStateException("Graph pipeline configuration is not approved");
        }
        return selected;
    }

    public Map<String, String> pins() {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("llm.provider", llmProvider);
        values.put("llm.model", llmModel);
        values.put("llm.revision", llmRevision);
        values.put("llm.reasoningEffort", llmReasoningEffort);
        values.put("llm.maxOutputTokens", number(llmMaxOutputTokens));
        values.put("embedding.provider", embeddingProvider);
        values.put("embedding.model", embeddingModel);
        values.put("embedding.revision", embeddingRevision);
        values.put("embedding.dimensions", number(embeddingDimensions));
        values.put("embedding.normalized", flag(embeddingNormalized));
        values.put("embedding.metric", embeddingMetric);
        values.put("embedding.pooling", embeddingPooling);
        values.put("embedding.maxInputTokens", number(embeddingMaxInputTokens));
        if (values.values().stream().anyMatch(GraphPipelineProperties::blank)) {
            throw new IllegalStateException(
                    "Graph pipeline provider/model revisions are not pinned");
        }
        if (!"cosine".equalsIgnoreCase(embeddingMetric)) {
            throw new IllegalStateException("Graph embedding metric must be cosine");
        }
        if (!"cls".equalsIgnoreCase(embeddingPooling)
                && !"mean".equalsIgnoreCase(embeddingPooling)) {
            throw new IllegalStateException("Graph embedding pooling must be cls or mean");
        }
        return Map.copyOf(values);
    }

    private static String number(Integer value) {
        return value == null || value <= 0 ? "" : value.toString();
    }

    private static String flag(Boolean value) {
        return value == null ? "" : value.toString();
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
