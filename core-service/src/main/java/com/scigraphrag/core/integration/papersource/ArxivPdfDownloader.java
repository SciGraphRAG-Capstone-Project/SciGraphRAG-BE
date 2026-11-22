package com.scigraphrag.core.integration.papersource;

import com.scigraphrag.core.integration.papersource.ArxivPdfRightsVerifier.AllowedPdf;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.springframework.stereotype.Component;

@Component
public class ArxivPdfDownloader {
    private static final long MAX_BYTES = 50_000_000;
    private final HttpClient client;

    public ArxivPdfDownloader() {
        this(
                HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(3))
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build());
    }

    ArxivPdfDownloader(HttpClient client) {
        this.client = client;
    }

    public InputStream open(AllowedPdf approved) throws IOException {
        if (!"https".equals(approved.url().getScheme())
                || !"arxiv.org".equals(approved.url().getHost())
                || !approved.url().getPath().equals("/pdf/" + approved.arxivVersion())) {
            throw new IllegalArgumentException("Unapproved PDF source");
        }
        HttpRequest request =
                HttpRequest.newBuilder(approved.url())
                        .timeout(Duration.ofSeconds(30))
                        .header("Accept", "application/pdf")
                        .GET()
                        .build();
        for (int attempt = 1; attempt <= 3; attempt++) {
            HttpResponse<InputStream> response;
            try {
                response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new IOException("PDF download interrupted", failure);
            } catch (IOException failure) {
                if (attempt == 3) throw failure;
                pause(attempt);
                continue;
            }
            if (response.statusCode() == 429 || response.statusCode() >= 500) {
                response.body().close();
                if (attempt == 3) throw new IOException("Approved PDF temporarily unavailable");
                pause(attempt);
                continue;
            }
            if (response.statusCode() != 200
                    || !response.headers()
                            .firstValue("Content-Type")
                            .orElse("")
                            .toLowerCase(java.util.Locale.ROOT)
                            .startsWith("application/pdf")) {
                response.body().close();
                throw new IOException("Approved PDF unavailable");
            }
            return new FilterInputStream(response.body()) {
                private long read;

                @Override
                public int read() throws IOException {
                    int value = super.read();
                    if (value != -1 && ++read > MAX_BYTES) throw new IOException("PDF too large");
                    return value;
                }

                @Override
                public int read(byte[] target, int offset, int length) throws IOException {
                    int count = super.read(target, offset, length);
                    if (count > 0 && (read += count) > MAX_BYTES)
                        throw new IOException("PDF too large");
                    return count;
                }
            };
        }
        throw new IOException("PDF download retry exhausted");
    }

    private static void pause(int attempt) throws IOException {
        try {
            Thread.sleep(100L * attempt);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IOException("PDF download interrupted", failure);
        }
    }
}
