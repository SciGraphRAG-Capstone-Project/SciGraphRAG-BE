package com.scigraphrag.core.integration.papersource;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.scigraphrag.core.modules.paper.enums.PaperIngestionMethod;
import com.scigraphrag.core.modules.paper.service.PaperImportReference;
import com.scigraphrag.core.modules.paper.service.port.PaperSourcePort;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SemanticScholarPaperSourceAdapterTest {
    private WireMockServer server;
    private SemanticScholarPaperSourceAdapter adapter;

    @BeforeEach
    void startProvider() {
        server = new WireMockServer(options().dynamicPort());
        server.start();
        adapter = new SemanticScholarPaperSourceAdapter(server.baseUrl(), "");
    }

    @AfterEach
    void stopProvider() {
        server.stop();
    }

    @Test
    void searchesCandidatesWithoutFetchingFullText() {
        server.stubFor(
                get(urlPathMatching("/graph/v1/paper/search"))
                        .willReturn(
                                aResponse()
                                        .withHeader("Content-Type", "application/json")
                                        .withBody(
                                                """
                                                {"data":[{"paperId":"paper-1","title":"Graph Study","year":2024,
                                                "externalIds":{"DOI":"10.1234/example","ArXiv":"2401.00001"},
                                                "openAccessPdf":{"url":"https://arxiv.org/pdf/2401.00001","license":"CCBY"}}]}
                                                """)));

        List<PaperSourcePort.PaperSearchCandidate> candidates =
                adapter.search(
                        new PaperSourcePort.PaperSearchQuery(
                                "graph study", 2020, 2026, List.of("SEMANTIC_SCHOLAR")));

        assertThat(candidates).hasSize(1);
        assertThat(candidates.getFirst().candidateId()).isEqualTo("paper-1");
        assertThat(candidates.getFirst().doi()).isEqualTo("10.1234/example");
        assertThat(candidates.getFirst().fullTextAvailability())
                .isEqualTo(PaperSourcePort.FullTextAvailability.UNKNOWN);
        assertThat(server.getAllServeEvents()).hasSize(1);
    }

    @Test
    void resolvesDoiAndArxivThroughTheSameProvider() {
        server.stubFor(
                get(urlPathMatching("/graph/v1/paper/.*"))
                        .willReturn(
                                aResponse()
                                        .withHeader("Content-Type", "application/json")
                                        .withBody(
                                                """
                                                {"paperId":"paper-1","title":"Graph Study",
                                                "externalIds":{"DOI":"10.1234/example","ArXiv":"2401.00001"},
                                                "openAccessPdf":{"url":"https://arxiv.org/pdf/2401.00001","license":"CCBY"}}
                                                """)));

        var doi =
                adapter.resolve(
                        new PaperImportReference(PaperIngestionMethod.DOI, "10.1234/example"));
        var arxiv =
                adapter.resolve(
                        new PaperImportReference(PaperIngestionMethod.ARXIV_ID, "2401.00001"));

        assertThat(doi).isPresent();
        assertThat(arxiv).isPresent();
        assertThat(doi.orElseThrow().providerId()).isEqualTo(arxiv.orElseThrow().providerId());
        assertThat(server.getAllServeEvents()).hasSize(2);
    }

    @Test
    void treatsMissingPaperAsUnavailableAndRejectsMalformedMetadata() {
        server.stubFor(
                get(urlPathMatching("/graph/v1/paper/.*")).willReturn(aResponse().withStatus(404)));
        assertThat(
                        adapter.resolve(
                                new PaperImportReference(
                                        PaperIngestionMethod.SEARCH_CANDIDATE, "paper-1")))
                .isEmpty();

        server.resetAll();
        server.stubFor(
                get(urlPathMatching("/graph/v1/paper/.*"))
                        .willReturn(aResponse().withBody("{\"paperId\":\"paper-1\"}")));
        assertThatThrownBy(
                        () ->
                                adapter.resolve(
                                        new PaperImportReference(
                                                PaperIngestionMethod.SEARCH_CANDIDATE, "paper-1")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("metadata");
    }

    @Test
    void neverFollowsProviderRedirects() {
        server.stubFor(
                get(urlPathMatching("/graph/v1/paper/search"))
                        .willReturn(
                                aResponse()
                                        .withStatus(302)
                                        .withHeader("Location", "http://127.0.0.1/private")));
        assertThatThrownBy(
                        () ->
                                adapter.search(
                                        new PaperSourcePort.PaperSearchQuery(
                                                "graph", null, null, List.of())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("302");
    }

    @Test
    void retriesRateLimitThenReturnsCandidates() {
        server.stubFor(
                get(urlPathMatching("/graph/v1/paper/search"))
                        .inScenario("rate-limit")
                        .whenScenarioStateIs("Started")
                        .willReturn(aResponse().withStatus(429))
                        .willSetStateTo("ready"));
        server.stubFor(
                get(urlPathMatching("/graph/v1/paper/search"))
                        .inScenario("rate-limit")
                        .whenScenarioStateIs("ready")
                        .willReturn(aResponse().withBody("{\"data\":[]}")));

        assertThat(
                        adapter.search(
                                new PaperSourcePort.PaperSearchQuery(
                                        "graph", null, null, List.of())))
                .isEmpty();
        assertThat(server.getAllServeEvents()).hasSize(2);
    }

    @Test
    void stopsAfterThreeTransientFailures() {
        server.stubFor(
                get(urlPathMatching("/graph/v1/paper/search"))
                        .willReturn(aResponse().withStatus(503)));

        assertThatThrownBy(
                        () ->
                                adapter.search(
                                        new PaperSourcePort.PaperSearchQuery(
                                                "graph", null, null, List.of())))
                .isInstanceOf(PaperSourceTransientException.class);
        assertThat(server.getAllServeEvents()).hasSize(3);
    }

    @Test
    void sendsConfiguredApiKeyOnlyInProviderHeader() {
        adapter = new SemanticScholarPaperSourceAdapter(server.baseUrl(), "sample-test-key");
        server.stubFor(
                get(urlPathMatching("/graph/v1/paper/search"))
                        .withHeader("x-api-key", equalTo("sample-test-key"))
                        .willReturn(aResponse().withBody("{\"data\":[]}")));

        assertThat(
                        adapter.search(
                                new PaperSourcePort.PaperSearchQuery(
                                        "graph", null, null, List.of())))
                .isEmpty();
        assertThat(server.getAllServeEvents()).hasSize(1);
    }

    @Test
    void limitsConcurrentSearchAndLookupAcrossEndpoints() {
        server.stubFor(
                get(urlPathMatching("/graph/v1/paper/search"))
                        .atPriority(1)
                        .willReturn(aResponse().withBody("{\"data\":[]}")));
        server.stubFor(
                get(urlPathMatching("/graph/v1/paper/.*")).willReturn(aResponse().withStatus(404)));
        var search =
                CompletableFuture.runAsync(
                        () ->
                                adapter.search(
                                        new PaperSourcePort.PaperSearchQuery(
                                                "graph", null, null, List.of())));
        var lookup =
                CompletableFuture.runAsync(
                        () ->
                                adapter.resolve(
                                        new PaperImportReference(
                                                PaperIngestionMethod.DOI, "10.1234/example")));
        CompletableFuture.allOf(search, lookup).join();
        var events = server.getAllServeEvents();
        assertThat(events).hasSize(2);
        assertThat(
                        Math.abs(
                                events.get(0).getRequest().getLoggedDate().getTime()
                                        - events.get(1).getRequest().getLoggedDate().getTime()))
                .isGreaterThanOrEqualTo(1000L);
    }

    @Test
    void honorsRetryAfterOnRateLimit() {
        server.stubFor(
                get(urlPathMatching("/graph/v1/paper/search"))
                        .inScenario("retry-after")
                        .whenScenarioStateIs("Started")
                        .willReturn(aResponse().withStatus(429).withHeader("Retry-After", "2"))
                        .willSetStateTo("ready"));
        server.stubFor(
                get(urlPathMatching("/graph/v1/paper/search"))
                        .inScenario("retry-after")
                        .whenScenarioStateIs("ready")
                        .willReturn(aResponse().withBody("{\"data\":[]}")));
        adapter.search(new PaperSourcePort.PaperSearchQuery("graph", null, null, List.of()));
        var events = server.getAllServeEvents();
        assertThat(events).hasSize(2);
        assertThat(
                        Math.abs(
                                events.get(0).getRequest().getLoggedDate().getTime()
                                        - events.get(1).getRequest().getLoggedDate().getTime()))
                .isGreaterThanOrEqualTo(1900L);
    }
}
