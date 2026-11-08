package com.scigraphrag.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class LegacyRuntimeDecommissionTest {

    private static final Path MAIN_JAVA = Path.of("src/main/java");
    private static final Path MAIN_RESOURCES = Path.of("src/main/resources");

    @Test
    void commercialAndTopicProfileComponentsAreAbsentFromActiveRuntime() throws IOException {
        List<Path> runtimeFiles;
        try (var javaFiles = Files.walk(MAIN_JAVA);
                var resourceFiles = Files.list(MAIN_RESOURCES)) {
            runtimeFiles =
                    java.util.stream.Stream.concat(
                                    javaFiles.filter(Files::isRegularFile),
                                    resourceFiles.filter(
                                            path ->
                                                    Files.isRegularFile(path)
                                                            && path.getFileName()
                                                                    .toString()
                                                                    .startsWith("application")
                                                            && path.getFileName()
                                                                    .toString()
                                                                    .endsWith(".yml")))
                            .toList();
        }

        String activeRuntime =
                runtimeFiles.stream()
                        .map(LegacyRuntimeDecommissionTest::readUtf8)
                        .reduce("", (left, right) -> left + "\n" + right);

        assertThat(activeRuntime)
                .doesNotContain("com.scigraphrag.core.modules.billing")
                .doesNotContain("com.scigraphrag.core.config.payment")
                .doesNotContain("com.scigraphrag.core.integration.payment")
                .doesNotContain("TopicProfile")
                .doesNotContain("/api/v1/plans")
                .doesNotContain("/api/v1/subscriptions")
                .doesNotContain("/api/v1/payments")
                .doesNotContain("/api/v1/credits")
                .doesNotContain("/api/v1/webhooks/payos")
                .doesNotContain("payos:");
    }

    private static String readUtf8(Path path) {
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new IllegalStateException(
                    "Cannot inspect active runtime file " + path, exception);
        }
    }
}
