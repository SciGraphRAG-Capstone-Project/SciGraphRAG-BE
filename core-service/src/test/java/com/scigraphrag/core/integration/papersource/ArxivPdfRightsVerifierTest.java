package com.scigraphrag.core.integration.papersource;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.scigraphrag.core.modules.paper.service.port.PaperSourcePort.PaperSourceRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ArxivPdfRightsVerifierTest {
    private WireMockServer server;
    private ArxivPdfRightsVerifier verifier;

    @BeforeEach
    void startSource() {
        server = new WireMockServer(options().dynamicPort());
        server.start();
        verifier = new ArxivPdfRightsVerifier(server.baseUrl());
    }

    @AfterEach
    void stopSource() {
        server.stop();
    }

    @Test
    void verifiesCanonicalArxivVersionAndLicenseWithoutTrustingProviderPdfUrl() {
        stubVersion("https://creativecommons.org/licenses/by/4.0/");
        var allowed = verifier.verify(paper("https://publisher.example/paper.pdf", "CCBY"));

        assertThat(allowed).isPresent();
        assertThat(allowed.orElseThrow().url().toString())
                .isEqualTo("https://arxiv.org/pdf/2401.00001v2");
        assertThat(allowed.orElseThrow().license()).isEqualTo("CC_BY");
        assertThat(server.getAllServeEvents()).hasSize(2);
    }

    @Test
    void usesDedicatedArxivApiEndpointWhileReadingLicenseFromTheWebEndpoint() {
        WireMockServer api = new WireMockServer(options().dynamicPort());
        api.start();
        try {
            api.stubFor(
                    get(urlEqualTo("/api/query?id_list=2401.00001"))
                            .willReturn(
                                    aResponse()
                                            .withBody(
                                                    "<feed><entry><id>http://arxiv.org/abs/2401.00001v2</id></entry></feed>")));
            server.stubFor(
                    get(urlEqualTo("/abs/2401.00001v2"))
                            .willReturn(
                                    aResponse()
                                            .withBody(
                                                    "<html><div class=\"abs-license\"><a href=\"https://creativecommons.org/licenses/by/4.0/\">view license</a></div></html>")));

            var splitVerifier = new ArxivPdfRightsVerifier(server.baseUrl(), api.baseUrl());

            assertThat(splitVerifier.verify(paper(null, null))).isPresent();
            assertThat(api.getAllServeEvents()).hasSize(1);
            assertThat(server.getAllServeEvents()).hasSize(1);
        } finally {
            api.stop();
        }
    }

    @Test
    void ignoresMissingOrNonArxivProviderPdfHintButRejectsConflictingProviderLicense() {
        stubVersion("https://creativecommons.org/licenses/by/4.0/");
        assertThat(verifier.verify(paper(null, null))).isPresent();

        server.resetRequests();
        assertThat(verifier.verify(paper("not a URL", "CCBY"))).isPresent();

        server.resetRequests();
        assertThat(verifier.verify(paper("https://publisher.example/paper.pdf", "CC0"))).isEmpty();
    }

    @Test
    void rejectsRestrictedAndUnknownLicenseAtTheArxivSource() {
        stubVersion("https://arxiv.org/licenses/nonexclusive-distrib/1.0/");
        assertThat(verifier.verify(paper("https://arxiv.org/pdf/2401.00001", "CCBY"))).isEmpty();
    }

    @Test
    void acceptsCcZeroAndVersionedPdfWithMatchingArxivEvidence() {
        stubVersion("https://creativecommons.org/publicdomain/zero/1.0/");
        server.stubFor(
                get(urlEqualTo("/api/query?id_list=2401.00001v2"))
                        .willReturn(
                                aResponse()
                                        .withBody(
                                                "<feed><entry><id>http://arxiv.org/abs/2401.00001v2</id></entry></feed>")));
        var approved = verifier.verify(paper("https://arxiv.org/pdf/2401.00001v2.pdf", "CC0"));
        assertThat(approved).isPresent();
        assertThat(approved.orElseThrow().license()).isEqualTo("CC0");
    }

    @Test
    void rejectsMissingOrMalformedArxivIdBeforeAnyNetworkRequest() {
        assertThat(verifier.verify(paper(null, "CCBY", null))).isEmpty();
        assertThat(verifier.verify(paper(null, "CCBY", "../../etc"))).isEmpty();
        assertThat(verifier.verify(paper(null, "CCBY", "2401.00001?download=1"))).isEmpty();
        assertThat(server.getAllServeEvents()).isEmpty();
    }

    @Test
    void rejectsMissingOrMaliciousVersionEvidence() {
        server.stubFor(
                get(urlEqualTo("/api/query?id_list=2401.00001"))
                        .willReturn(
                                aResponse()
                                        .withBody(
                                                "<feed><entry><id>http://arxiv.org/abs/2401.00002v2</id></entry></feed>")));
        assertThat(verifier.verify(paper("https://arxiv.org/pdf/2401.00001", "CCBY"))).isEmpty();

        server.resetAll();
        server.stubFor(
                get(urlEqualTo("/api/query?id_list=2401.00001"))
                        .willReturn(
                                aResponse()
                                        .withBody(
                                                "<!DOCTYPE feed [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><feed><entry><id>&x;</id></entry></feed>")));
        assertThat(verifier.verify(paper("https://arxiv.org/pdf/2401.00001", "CCBY"))).isEmpty();

        server.resetAll();
        server.stubFor(
                get(urlEqualTo("/api/query?id_list=2401.00001"))
                        .willReturn(aResponse().withStatus(503)));
        assertThatThrownBy(() -> verifier.verify(paper("https://arxiv.org/pdf/2401.00001", "CCBY")))
                .isInstanceOf(PaperSourceTransientException.class);
    }

    @Test
    void rejectsVersionMismatchAndMissingLicense() {
        stubVersion("https://creativecommons.org/licenses/by/4.0/");
        server.stubFor(
                get(urlEqualTo("/api/query?id_list=2401.00001v1"))
                        .willReturn(
                                aResponse()
                                        .withBody(
                                                "<feed><entry><id>http://arxiv.org/abs/2401.00001v2</id></entry></feed>")));
        assertThat(verifier.verify(paper(null, "CCBY", "2401.00001v1"))).isEmpty();

        server.resetAll();
        server.stubFor(
                get(urlEqualTo("/api/query?id_list=2401.00001"))
                        .willReturn(
                                aResponse()
                                        .withBody(
                                                "<feed><entry><id>http://arxiv.org/abs/2401.00001v2</id></entry></feed>")));
        server.stubFor(
                get(urlEqualTo("/abs/2401.00001v2"))
                        .willReturn(aResponse().withBody("<html><body>No license</body></html>")));
        assertThat(verifier.verify(paper("https://arxiv.org/pdf/2401.00001", "CCBY"))).isEmpty();
    }

    private void stubVersion(String licenseUrl) {
        server.stubFor(
                get(urlEqualTo("/api/query?id_list=2401.00001"))
                        .willReturn(
                                aResponse()
                                        .withBody(
                                                """
                                                <feed><entry><id>http://arxiv.org/abs/2401.00001v2</id></entry></feed>
                                                """)));
        server.stubFor(
                get(urlEqualTo("/abs/2401.00001v2"))
                        .willReturn(
                                aResponse()
                                        .withBody(
                                                "<html><div class=\"abs-license\"><a href=\""
                                                        + licenseUrl
                                                        + "\">view license</a></div></html>")));
    }

    private static PaperSourceRecord paper(String pdfUrl, String license) {
        return paper(pdfUrl, license, "2401.00001");
    }

    private static PaperSourceRecord paper(String pdfUrl, String license, String arxivId) {
        return new PaperSourceRecord(
                "paper-1", "Graph Study", null, arxivId, 2024, pdfUrl, license);
    }
}
