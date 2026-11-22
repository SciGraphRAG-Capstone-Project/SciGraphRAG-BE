package com.scigraphrag.core.modules.paper.mapper;

import static org.assertj.core.api.Assertions.assertThat;

import com.scigraphrag.core.modules.paper.dto.request.PaperSearchRequest;
import com.scigraphrag.core.modules.paper.service.port.PaperSourcePort;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

class PaperMapperTest {
    private final PaperMapper mapper = Mappers.getMapper(PaperMapper.class);

    @Test
    void mapsSearchCandidateAndRequestToPublicContract() {
        var query =
                mapper.toQuery(
                        new PaperSearchRequest(
                                "graph retrieval", 2020, 2026, List.of("SEMANTIC_SCHOLAR")));
        assertThat(query.sources()).containsExactly("SEMANTIC_SCHOLAR");
        var response =
                mapper.toResponses(
                        List.of(
                                new PaperSourcePort.PaperSearchCandidate(
                                        "s2-1",
                                        "Graph Study",
                                        "SEMANTIC_SCHOLAR",
                                        "s2-1",
                                        "10.1234/example",
                                        "2401.00001",
                                        2024,
                                        PaperSourcePort.FullTextAvailability.AVAILABLE)));
        assertThat(response).hasSize(1);
        assertThat(response.getFirst().candidateId()).isEqualTo("s2-1");
        assertThat(response.getFirst().source()).isEqualTo("SEMANTIC_SCHOLAR");
        assertThat(response.getFirst().doi()).isEqualTo("10.1234/example");
    }
}
