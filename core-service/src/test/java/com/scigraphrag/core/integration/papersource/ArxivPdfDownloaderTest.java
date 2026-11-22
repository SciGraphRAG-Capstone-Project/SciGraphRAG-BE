package com.scigraphrag.core.integration.papersource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.scigraphrag.core.integration.papersource.ArxivPdfRightsVerifier.AllowedPdf;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ArxivPdfDownloaderTest {
    private final HttpClient client = mock(HttpClient.class);
    private final ArxivPdfDownloader downloader = new ArxivPdfDownloader(client);

    @Test
    void streamsApprovedPdfOnlyFromPinnedArxivVersion() throws Exception {
        HttpResponse<java.io.InputStream> response = mockResponse(200, "application/pdf");
        when(response.body()).thenReturn(new ByteArrayInputStream(new byte[] {37, 80, 68, 70}));
        doReturn(response).when(client).send(any(), any());

        try (var content = downloader.open(allowed("https://arxiv.org/pdf/2401.00001v2"))) {
            assertThat(content.readAllBytes()).isEqualTo(new byte[] {37, 80, 68, 70});
        }
    }

    @Test
    void rejectsForgedHostBeforeNetworkAndDoesNotFollowRedirect() throws Exception {
        assertThatThrownBy(
                        () ->
                                downloader.open(
                                        allowed("https://arxiv.org.evil.org/pdf/2401.00001v2")))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(client);

        HttpResponse<java.io.InputStream> response = mockResponse(302, "text/html");
        when(response.body()).thenReturn(new ByteArrayInputStream(new byte[0]));
        doReturn(response).when(client).send(any(), any());
        assertThatThrownBy(() -> downloader.open(allowed("https://arxiv.org/pdf/2401.00001v2")))
                .isInstanceOf(java.io.IOException.class);
    }

    @Test
    void retriesTemporaryPdfFailureThenStreamsApprovedVersion() throws Exception {
        HttpResponse<java.io.InputStream> unavailable = mockResponse(503, "text/plain");
        when(unavailable.body()).thenReturn(new ByteArrayInputStream(new byte[0]));
        HttpResponse<java.io.InputStream> ready = mockResponse(200, "application/pdf");
        when(ready.body()).thenReturn(new ByteArrayInputStream(new byte[] {37, 80, 68, 70}));
        doReturn(unavailable, ready).when(client).send(any(), any());

        try (var content = downloader.open(allowed("https://arxiv.org/pdf/2401.00001v2"))) {
            assertThat(content.readAllBytes()).isEqualTo(new byte[] {37, 80, 68, 70});
        }
        verify(client, times(2)).send(any(), any());
    }

    private HttpResponse<java.io.InputStream> mockResponse(int status, String contentType) {
        @SuppressWarnings("unchecked")
        HttpResponse<java.io.InputStream> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.headers())
                .thenReturn(
                        HttpHeaders.of(
                                Map.of("Content-Type", List.of(contentType)),
                                (name, value) -> true));
        return response;
    }

    private static AllowedPdf allowed(String url) {
        return new AllowedPdf(
                URI.create(url),
                "2401.00001v2",
                "CC_BY",
                "https://creativecommons.org/licenses/by/4.0/");
    }
}
