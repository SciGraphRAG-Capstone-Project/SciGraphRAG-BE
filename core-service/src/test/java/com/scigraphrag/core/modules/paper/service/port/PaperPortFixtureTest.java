package com.scigraphrag.core.modules.paper.service.port;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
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
            assertThat(query.sources()).containsExactly("ARXIV");
            assertThat(result.sourceReference()).isEqualTo("2401.00001");
            assertThat(result.fullTextAvailability())
                    .isEqualTo(PaperSourcePort.FullTextAvailability.AVAILABLE);
        }
    }

    private InputStream resource(String name) {
        return getClass().getResourceAsStream("/contracts/" + name);
    }
}
