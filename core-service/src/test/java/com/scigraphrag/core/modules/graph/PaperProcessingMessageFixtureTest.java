package com.scigraphrag.core.modules.graph;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PaperProcessingMessageFixtureTest {
    private static final Set<String> ENVELOPE_FIELDS =
            Set.of(
                    "messageId",
                    "messageType",
                    "schemaVersion",
                    "occurredAt",
                    "producer",
                    "correlationId",
                    "causationId",
                    "aggregateId",
                    "idempotencyKey",
                    "data");
    private static final Set<String> COMMAND_DATA_FIELDS =
            Set.of(
                    "projectId",
                    "jobId",
                    "paperId",
                    "sourceId",
                    "processingRunId",
                    "configurationId",
                    "sourceObject",
                    "parseLimits",
                    "chunking",
                    "previousProcessingRunId");
    private static final Set<String> OBJECT_REFERENCE_FIELDS =
            Set.of("key", "sha256", "contentType", "sizeBytes");
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void processAndReprocessCommandsUseTheSameStrictVersionedContract() throws IOException {
        JsonNode process = fixture("process-paper-v1.json");
        JsonNode reprocess = fixture("reprocess-paper-v1.json");

        assertCommand(process, "PROCESS_PAPER");
        assertThat(process.required("data").required("previousProcessingRunId").isNull()).isTrue();

        assertCommand(reprocess, "REPROCESS_PAPER");
        UUID.fromString(reprocess.required("data").required("previousProcessingRunId").asText());
    }

    @Test
    void paperResultFixturesPreserveLineageAndCanonicalArtifactNames() throws IOException {
        JsonNode command = fixture("process-paper-v1.json");
        JsonNode success = fixture("paper-processed-v1.json");
        JsonNode failure = fixture("paper-processing-failed-v1.json");

        assertResultEnvelope(success, "PAPER_PROCESSED");
        assertResultEnvelope(failure, "OPERATION_FAILED");
        for (JsonNode result : Set.of(success, failure)) {
            assertThat(result.required("causationId").asText())
                    .isEqualTo(command.required("messageId").asText());
            assertThat(result.required("aggregateId").asText())
                    .isEqualTo(result.required("data").required("processingRunId").asText());
            for (String field : Set.of("projectId", "jobId", "paperId", "sourceId")) {
                assertThat(result.required("data").required(field).asText())
                        .isEqualTo(command.required("data").required(field).asText());
            }
        }

        JsonNode successData = success.required("data");
        assertObjectReference(successData.required("parseArtifact"));
        assertObjectReference(successData.required("chunkArtifact"));
        assertThat(successData.required("parseArtifact").required("key").asText())
                .endsWith("/parse-artifact.json");
        assertThat(successData.required("chunkArtifact").required("key").asText())
                .endsWith("/chunk-artifact.json");

        JsonNode failureData = failure.required("data");
        assertThat(fieldNames(failureData))
                .containsExactlyInAnyOrder(
                        "projectId",
                        "jobId",
                        "paperId",
                        "sourceId",
                        "processingRunId",
                        "code",
                        "detail",
                        "retryable");
        assertThat(failureData.required("retryable").asBoolean()).isFalse();
    }

    private void assertCommand(JsonNode command, String type) {
        assertEnvelope(command, type, "core-platform-service");
        JsonNode data = command.required("data");
        assertThat(fieldNames(data)).isEqualTo(COMMAND_DATA_FIELDS);
        assertThat(command.required("aggregateId").asText())
                .isEqualTo(data.required("processingRunId").asText());
        assertObjectReference(data.required("sourceObject"));
        assertThat(data.required("sourceObject").required("contentType").asText())
                .isEqualTo("application/pdf");
    }

    private void assertResultEnvelope(JsonNode result, String type) {
        assertEnvelope(result, type, "ai-worker");
    }

    private void assertEnvelope(JsonNode message, String type, String producer) {
        assertThat(fieldNames(message)).isEqualTo(ENVELOPE_FIELDS);
        assertThat(message.required("messageType").asText()).isEqualTo(type);
        assertThat(message.required("schemaVersion").asInt()).isEqualTo(1);
        assertThat(message.required("producer").asText()).isEqualTo(producer);
        UUID.fromString(message.required("messageId").asText());
        UUID.fromString(message.required("correlationId").asText());
        UUID.fromString(message.required("aggregateId").asText());
        assertThat(message.required("idempotencyKey").asText()).isNotBlank();
    }

    private void assertObjectReference(JsonNode reference) {
        assertThat(fieldNames(reference)).isEqualTo(OBJECT_REFERENCE_FIELDS);
        assertThat(reference.required("sha256").asText()).matches("[0-9a-f]{64}");
        assertThat(reference.required("sizeBytes").asLong()).isPositive();
    }

    private JsonNode fixture(String name) throws IOException {
        try (var stream = getClass().getResourceAsStream("/contracts/" + name)) {
            assertThat(stream).isNotNull();
            return mapper.readTree(stream);
        }
    }

    private static Set<String> fieldNames(JsonNode node) {
        Set<String> fields = new HashSet<>();
        node.fieldNames().forEachRemaining(fields::add);
        return fields;
    }
}
