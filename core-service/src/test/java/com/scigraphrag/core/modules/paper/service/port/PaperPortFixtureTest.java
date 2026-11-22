package com.scigraphrag.core.modules.paper.service.port;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.InputStream;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class PaperPortFixtureTest {
    private final JsonMapper mapper = JsonMapper.builder().build();

    @Test
    void searchFixturesMatchApprovedRequestAndCandidateShapes() throws Exception {
        try (InputStream request = resource("paper-search-request.json");
                InputStream candidate = resource("paper-search-candidate.json")) {
            PaperSourcePort.PaperSearchQuery query =
                    mapper.readValue(request, PaperSourcePort.PaperSearchQuery.class);
            PaperSourcePort.PaperSearchCandidate result =
                    mapper.readValue(candidate, PaperSourcePort.PaperSearchCandidate.class);

            assertThat(query.query()).isEqualTo("graph retrieval");
            assertThat(query.sources()).containsExactly("SEMANTIC_SCHOLAR");
            assertThat(result.sourceReference()).isEqualTo("s2-paper-2401-00001");
            assertThat(result.fullTextAvailability())
                    .isEqualTo(PaperSourcePort.FullTextAvailability.AVAILABLE);
        }
    }

    @Test
    void rejectsInvalidSearchBoundsBeforeCallingAProvider() {
        assertThatThrownBy(() -> new PaperSourcePort.PaperSearchQuery("x", null, null, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () -> new PaperSourcePort.PaperSearchQuery("query", 2027, 2026, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () ->
                                new PaperSourcePort.PaperSearchQuery(
                                        "query", null, null, List.of("SEMANTIC_SCHOLAR", "ARXIV")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () ->
                                new PaperSourcePort.PaperSearchQuery(
                                        "query", null, null, List.of("ARXIV")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private InputStream resource(String name) {
        return getClass().getResourceAsStream("/contracts/" + name);
    }
}
