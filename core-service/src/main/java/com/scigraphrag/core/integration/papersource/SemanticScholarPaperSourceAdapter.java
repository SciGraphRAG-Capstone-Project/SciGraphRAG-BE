package com.scigraphrag.core.integration.papersource;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.modules.paper.service.PaperImportReference;
import com.scigraphrag.core.modules.paper.service.port.PaperSourcePort;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public class SemanticScholarPaperSourceAdapter implements PaperSourcePort {
    private static final int MAX_RESPONSE_BYTES = 2_000_000;
    private static final String FIELDS = "paperId,title,year,externalIds,openAccessPdf";

    private final URI baseUri;
    private final String apiKey;
    private final HttpClient client;
    private final long intervalNanos;
    private final Object rateLock = new Object();
    private long nextRequestNanos;
    private final ObjectMapper mapper = new ObjectMapper();

    public SemanticScholarPaperSourceAdapter(String baseUrl, String apiKey) {
        this(baseUrl, apiKey, Duration.ofMillis(1100));
    }

    public SemanticScholarPaperSourceAdapter(
            String baseUrl, String apiKey, Duration minRequestInterval) {
        if (minRequestInterval == null || minRequestInterval.compareTo(Duration.ofSeconds(1)) <= 0)
            throw new IllegalArgumentException("Semantic Scholar interval must exceed one second");
        this.intervalNanos = minRequestInterval.toNanos();
        this.baseUri = URI.create(baseUrl);
        if (baseUri.getHost() == null
                || !("https".equals(baseUri.getScheme())
                        || ("http".equals(baseUri.getScheme())
                                && "localhost".equals(baseUri.getHost())))) {
            throw new IllegalArgumentException("Invalid Semantic Scholar endpoint");
        }
        this.apiKey = apiKey;
        this.client =
                HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(3))
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build();
    }

    @Override
    public List<PaperSearchCandidate> search(PaperSearchQuery query) {
        StringBuilder path =
                new StringBuilder("/graph/v1/paper/search?query=")
                        .append(encode(query.query()))
                        .append("&limit=20&fields=")
                        .append(encode(FIELDS));
        if (query.yearFrom() != null || query.yearTo() != null) {
            path.append("&year=")
                    .append(query.yearFrom() == null ? "" : query.yearFrom())
                    .append('-')
                    .append(query.yearTo() == null ? "" : query.yearTo());
        }
        JsonNode results = fetch(path.toString(), false).path("data");
        if (!results.isArray()) throw new IllegalStateException("Invalid Paper search response");
        List<PaperSearchCandidate> candidates = new ArrayList<>();
        for (JsonNode result : results) {
            PaperSourceRecord paper = readPaper(result);
            candidates.add(
                    new PaperSearchCandidate(
                            paper.providerId(),
                            paper.title(),
                            "SEMANTIC_SCHOLAR",
                            paper.providerId(),
                            paper.doi(),
                            paper.arxivId(),
                            paper.publicationYear(),
                            paper.arxivId() == null
                                    ? FullTextAvailability.UNAVAILABLE
                                    : FullTextAvailability.UNKNOWN));
        }
        return List.copyOf(candidates);
    }

    @Override
    public Optional<PaperSourceRecord> resolve(PaperImportReference reference) {
        String id =
                switch (reference.method()) {
                    case DOI -> "DOI:" + reference.reference();
                    case ARXIV_ID -> "ARXIV:" + reference.reference();
                    case SEARCH_CANDIDATE -> reference.reference();
                    default ->
                            throw new IllegalArgumentException("Unsupported Paper source method");
                };
        JsonNode result =
                fetch("/graph/v1/paper/" + encode(id) + "?fields=" + encode(FIELDS), true);
        return result == null ? Optional.empty() : Optional.of(readPaper(result));
    }

    private JsonNode fetch(String path, boolean missingAllowed) {
        HttpRequest.Builder request =
                HttpRequest.newBuilder(baseUri.resolve(path))
                        .timeout(Duration.ofSeconds(8))
                        .header("Accept", "application/json")
                        .GET();
        if (apiKey != null && !apiKey.isBlank()) request.header("x-api-key", apiKey);
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                awaitRequestSlot();
                HttpResponse<java.io.InputStream> response =
                        client.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
                try (var body = response.body()) {
                    if (response.statusCode() == 404 && missingAllowed) return null;
                    if (response.statusCode() == 429 || response.statusCode() >= 500) {
                        if (response.statusCode() == 429) honorRetryAfter(response);
                        if (attempt == 3)
                            throw new PaperSourceTransientException("Paper provider unavailable");
                    } else if (response.statusCode() != 200) {
                        throw new IllegalStateException(
                                "Paper provider returned " + response.statusCode());
                    } else {
                        byte[] bytes = body.readNBytes(MAX_RESPONSE_BYTES + 1);
                        if (bytes.length > MAX_RESPONSE_BYTES)
                            throw new IllegalStateException("Paper provider response too large");
                        return mapper.readTree(bytes);
                    }
                }
            } catch (IOException failure) {
                if (attempt == 3)
                    throw new PaperSourceTransientException("Paper provider unavailable", failure);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new PaperSourceTransientException("Paper provider interrupted", failure);
            }
        }
        throw new IllegalStateException("Paper provider retry exhausted");
    }

    private void awaitRequestSlot() throws InterruptedException {
        synchronized (rateLock) {
            long remaining;
            while ((remaining = nextRequestNanos - System.nanoTime()) > 0) {
                java.util.concurrent.TimeUnit.NANOSECONDS.timedWait(rateLock, remaining);
            }
            nextRequestNanos = System.nanoTime() + intervalNanos;
            rateLock.notifyAll();
        }
    }

    private void honorRetryAfter(HttpResponse<?> response) {
        String header = response.headers().firstValue("Retry-After").orElse(null);
        if (header == null) return;
        Duration delay;
        try {
            delay = Duration.ofSeconds(Long.parseLong(header.trim()));
        } catch (NumberFormatException ignored) {
            try {
                delay =
                        Duration.between(
                                java.time.Instant.now(),
                                ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME)
                                        .toInstant());
            } catch (RuntimeException invalidDate) {
                return;
            }
        }
        if (delay.isNegative() || delay.isZero()) return;
        if (delay.compareTo(Duration.ofSeconds(30)) > 0)
            throw new PaperSourceTransientException("Paper provider rate limited");
        synchronized (rateLock) {
            long requested = System.nanoTime() + delay.toNanos();
            if (requested - nextRequestNanos > 0) nextRequestNanos = requested;
            rateLock.notifyAll();
        }
    }

    private static PaperSourceRecord readPaper(JsonNode node) {
        String id = text(node.path("paperId"));
        String title = text(node.path("title"));
        if (id == null || title == null)
            throw new IllegalStateException("Invalid Paper provider metadata");
        JsonNode identifiers = node.path("externalIds");
        JsonNode pdf = node.path("openAccessPdf");
        return new PaperSourceRecord(
                id,
                title,
                text(identifiers.path("DOI")),
                text(identifiers.path("ArXiv")),
                node.path("year").isInt() ? node.path("year").asInt() : null,
                text(pdf.path("url")),
                text(pdf.path("license")));
    }

    private static String text(JsonNode node) {
        return node.isTextual() && !node.asText().isBlank() ? node.asText() : null;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
