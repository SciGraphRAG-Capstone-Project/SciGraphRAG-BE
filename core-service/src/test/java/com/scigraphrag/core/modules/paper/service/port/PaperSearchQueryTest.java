package com.scigraphrag.core.modules.paper.service.port;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scigraphrag.core.modules.paper.dto.request.PaperSearchRequest;
import java.util.List;
import org.junit.jupiter.api.Test;

class PaperSearchQueryTest {
    @Test
    void acceptsBoundaryYearsAndDefaultsSources() {
        var query = new PaperSourcePort.PaperSearchQuery("graph", 1000, 3000, null);
        assertThat(query.sources()).isEmpty();
        assertThat(
                        new PaperSourcePort.PaperSearchQuery(
                                        "graph", null, null, List.of("SEMANTIC_SCHOLAR"))
                                .sources())
                .containsExactly("SEMANTIC_SCHOLAR");
    }

    @Test
    void rejectsInvalidQueries() {
        for (String value : new String[] {null, "x", "  ", "x".repeat(1001)}) {
            assertThatThrownBy(() -> new PaperSourcePort.PaperSearchQuery(value, null, null, null))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("query");
        }
    }

    @Test
    void rejectsOutOfRangeOrReversedYears() {
        for (Integer[] years :
                new Integer[][] {
                    {999, null}, {3001, null}, {null, 999}, {null, 3001}, {2020, 2019}
                }) {
            assertThatThrownBy(
                            () ->
                                    new PaperSourcePort.PaperSearchQuery(
                                            "graph", years[0], years[1], null))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("year range");
        }
        assertThat(new PaperSearchRequest("graph", null, 2020, null).isYearRangeValid()).isTrue();
        assertThat(new PaperSearchRequest("graph", 2020, null, null).isYearRangeValid()).isTrue();
        assertThat(new PaperSearchRequest("graph", 2020, 2020, null).isYearRangeValid()).isTrue();
        assertThat(new PaperSearchRequest("graph", 2021, 2020, null).isYearRangeValid()).isFalse();
    }

    @Test
    void rejectsUnsupportedOrMultipleSources() {
        for (List<String> sources :
                List.of(List.of("ARXIV"), List.of("SEMANTIC_SCHOLAR", "SEMANTIC_SCHOLAR"))) {
            assertThatThrownBy(
                            () ->
                                    new PaperSourcePort.PaperSearchQuery(
                                            "graph", null, null, sources))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("sources");
        }
    }
}
