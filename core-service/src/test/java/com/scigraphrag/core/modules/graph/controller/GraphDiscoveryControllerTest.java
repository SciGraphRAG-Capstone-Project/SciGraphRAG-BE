package com.scigraphrag.core.modules.graph.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.modules.graph.dto.request.GraphQueryRequest;
import com.scigraphrag.core.modules.graph.dto.request.GraphQueryRequest.QueryType;
import com.scigraphrag.core.modules.graph.service.GraphDiscoveryService;
import com.scigraphrag.core.modules.graph.service.ResearchResultService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class GraphDiscoveryControllerTest {

    @Test
    void exposesJacksonTwoProviderDataAsThePublicJsonContract() throws Exception {
        GraphDiscoveryService discovery = mock(GraphDiscoveryService.class);
        ObjectMapper internalMapper = new ObjectMapper();
        when(discovery.query(any(), any(), any(), any(), any()))
                .thenReturn(
                        internalMapper.readTree(
                                """
                                {
                                  "buildId": "f5e7b287-014d-4e8f-9345-1d36aab6fff8",
                                  "nodes": [{"id": "entity-1", "label": "GraphRAG"}],
                                  "edges": [],
                                  "truncated": false
                                }
                                """));
        var controller =
                new GraphDiscoveryController(
                        discovery, mock(ResearchResultService.class), internalMapper);

        var response =
                controller.query(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        null,
                        new GraphQueryRequest(
                                QueryType.SEARCH,
                                "GraphRAG",
                                List.of(),
                                List.of(),
                                List.of(),
                                2,
                                100));
        var publicMapper = JsonMapper.builder().build();
        var publicJson = publicMapper.readTree(publicMapper.writeValueAsBytes(response));

        assertThat(publicJson.path("data").path("buildId").stringValue())
                .isEqualTo("f5e7b287-014d-4e8f-9345-1d36aab6fff8");
        assertThat(publicJson.path("data").path("nodes").get(0).path("label").stringValue())
                .isEqualTo("GraphRAG");
        assertThat(publicJson.path("data").path("truncated").asBoolean()).isFalse();
        assertThat(publicJson.path("data").has("containerNode")).isFalse();
    }
}
