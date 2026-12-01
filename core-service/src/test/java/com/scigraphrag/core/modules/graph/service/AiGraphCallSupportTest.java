package com.scigraphrag.core.modules.graph.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.integration.ai.config.AiApiClientException;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class AiGraphCallSupportTest {
    @ParameterizedTest
    @MethodSource("providerErrors")
    void mapsProviderStatusesToApprovedPublicErrors(
            int providerStatus, int publicStatus, ErrorCode errorCode) {
        var mapped = AiGraphCallSupport.map(new AiApiClientException(providerStatus, "operation"));

        assertThat(mapped.status().value()).isEqualTo(publicStatus);
        assertThat(mapped.errorCode()).isEqualTo(errorCode);
    }

    @Test
    void mapsUnknownRuntimeFailureToUnavailableWithoutFabricatedResult() {
        var mapped = AiGraphCallSupport.map(new IllegalStateException("provider failed"));

        assertThat(mapped.status().value()).isEqualTo(503);
        assertThat(mapped.errorCode()).isEqualTo(ErrorCode.AI_SERVICE_UNAVAILABLE);
    }

    @Test
    void preservesActionableEmbeddingMismatchWithoutLeakingProviderDetail() {
        var mapped =
                AiGraphCallSupport.map(
                        new AiApiClientException(422, "graphQa", "GRAPH_EMBEDDING_INCOMPATIBLE"));

        assertThat(mapped.status().value()).isEqualTo(422);
        assertThat(mapped.errorCode()).isEqualTo(ErrorCode.GRAPH_EMBEDDING_INCOMPATIBLE);
    }

    private static Stream<Arguments> providerErrors() {
        return Stream.of(
                Arguments.of(404, 404, ErrorCode.RESOURCE_NOT_FOUND),
                Arguments.of(409, 409, ErrorCode.BUILD_VERSION_CONFLICT),
                Arguments.of(400, 422, ErrorCode.VALIDATION_ERROR),
                Arguments.of(422, 422, ErrorCode.VALIDATION_ERROR),
                Arguments.of(401, 503, ErrorCode.AI_SERVICE_UNAVAILABLE),
                Arguments.of(503, 503, ErrorCode.AI_SERVICE_UNAVAILABLE));
    }
}
