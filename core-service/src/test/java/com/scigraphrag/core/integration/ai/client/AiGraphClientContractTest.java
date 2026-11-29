package com.scigraphrag.core.integration.ai.client;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.PostMapping;

class AiGraphClientContractTest {
    @Test
    void exposesAllApprovedInternalGraphProviderOperationsAtExactPaths() {
        Map<String, String> operations =
                Stream.of(AiGraphClient.class.getDeclaredMethods())
                        .collect(
                                Collectors.toMap(
                                        Method::getName,
                                        method ->
                                                method.getAnnotation(PostMapping.class)
                                                        .value()[0]));

        assertThat(operations)
                .containsExactlyInAnyOrderEntriesOf(
                        Map.of(
                                "query", "/internal/v1/graph/query",
                                "evidence", "/internal/v1/graph/evidence",
                                "qa", "/internal/v1/graph/qa",
                                "hiddenPaths", "/internal/v1/graph/hidden-paths",
                                "hiddenPathOverview", "/internal/v1/graph/hidden-paths/overview",
                                "assertions", "/internal/v1/graph/assertions/search",
                                "curate", "/internal/v1/graph/curation-actions",
                                "validateFinding", "/internal/v1/graph/findings/validate"));
    }
}
