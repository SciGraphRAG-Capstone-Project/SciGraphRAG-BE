package com.scigraphrag.core.modules.graph;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class GraphBuildMessageFixtureTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void buildCommandPinsProjectJobBuildAndManifest() throws IOException {
        JsonNode command = fixture("build-graph-v1.json");
        assertEnvelope(command, "BUILD_GRAPH");
        JsonNode data = command.required("data");
        assertThat(command.required("aggregateId").asText())
                .isEqualTo(data.required("buildId").asText());
        for (String field :
                List.of(
                        "projectId",
                        "jobId",
                        "buildId",
                        "paperManifestId",
                        "ontologyReleaseId",
                        "requestedByMemberId")) {
            UUID.fromString(data.required(field).asText());
        }
        assertThat(data.required("manifestObjectKey").asText()).isNotBlank();
        assertThat(data.required("manifestHash").asText()).matches("[0-9a-f]{64}");
    }

    @Test
    void resultFixturesPreserveImmutableLineageAndExplicitGateOutcomes() throws IOException {
        JsonNode command = fixture("build-graph-v1.json");
        JsonNode success = fixture("graph-built-v1.json");
        JsonNode failure = fixture("graph-build-failed-v1.json");
        assertEnvelope(success, "GRAPH_BUILT");
        assertEnvelope(failure, "OPERATION_FAILED");
        for (JsonNode result : List.of(success, failure)) {
            assertThat(result.required("causationId").asText())
                    .isEqualTo(command.required("messageId").asText());
            for (String field : List.of("projectId", "jobId", "buildId", "manifestHash")) {
                assertThat(result.required("data").required(field).asText())
                        .isEqualTo(command.required("data").required(field).asText());
            }
        }
        for (String gate :
                List.of(
                        "artifactGatePassed",
                        "scientificGatePassed",
                        "integrityGatePassed",
                        "retrievalReadinessGatePassed")) {
            assertThat(success.required("data").required(gate).asBoolean()).isTrue();
        }
        assertThat(failure.required("data").required("failureCode").asText()).isNotBlank();
    }

    private JsonNode fixture(String name) throws IOException {
        try (var stream = getClass().getResourceAsStream("/contracts/" + name)) {
            assertThat(stream).isNotNull();
            return mapper.readTree(stream);
        }
    }

    private static void assertEnvelope(JsonNode message, String type) {
        assertThat(message.required("messageType").asText()).isEqualTo(type);
        assertThat(message.required("schemaVersion").asInt()).isEqualTo(1);
        UUID.fromString(message.required("messageId").asText());
        UUID.fromString(message.required("correlationId").asText());
        UUID.fromString(message.required("aggregateId").asText());
        assertThat(message.required("idempotencyKey").asText()).isNotBlank();
    }
}
