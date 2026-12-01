package com.scigraphrag.core.integration.papersource;

import com.scigraphrag.core.modules.paper.service.port.PaperSourcePort.PaperSourceRecord;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

public class ArxivPdfRightsVerifier {
    private static final Pattern ARXIV_ID =
            Pattern.compile("^(?:\\d{4}\\.\\d{4,5}|[a-z][a-z.\\-]+/\\d{7})(?:v\\d+)?$");
    private static final Pattern VERSIONED_ID =
            Pattern.compile("^(?:\\d{4}\\.\\d{4,5}|[a-z][a-z.\\-]+/\\d{7})v\\d+$");
    private static final Pattern LICENSE_LINK =
            Pattern.compile("(?is)<div\\s+class=\"abs-license\"[^>]*>\\s*<a\\s+href=\"([^\"]+)\"");
    private final URI webBaseUri;
    private final URI apiBaseUri;
    private final HttpClient client =
            HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(3))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build();

    public ArxivPdfRightsVerifier(String baseUrl) {
        this(baseUrl, apiBaseUrl(baseUrl));
    }

    ArxivPdfRightsVerifier(String webBaseUrl, String apiBaseUrl) {
        webBaseUri = validatedEndpoint(webBaseUrl);
        apiBaseUri = validatedEndpoint(apiBaseUrl);
    }

    public Optional<AllowedPdf> verify(PaperSourceRecord paper) {
        String arxivId = paper.arxivId();
        if (arxivId == null || !ARXIV_ID.matcher(arxivId).matches()) return Optional.empty();

        String version = lookupVersion(arxivId);
        if (version == null
                || (VERSIONED_ID.matcher(arxivId).matches() && !arxivId.equals(version)))
            return Optional.empty();
        String licenseUrl = readLicense(version);
        String license = classifyLicense(licenseUrl);
        if (license == null) return Optional.empty();
        String providerLicense = normalizeProviderLicense(paper.pdfLicense());
        if (providerLicense != null && !license.equals(providerLicense)) return Optional.empty();
        return Optional.of(
                new AllowedPdf(
                        URI.create("https://arxiv.org/pdf/" + version),
                        version,
                        license,
                        licenseUrl));
    }

    private String lookupVersion(String id) {
        try {
            byte[] feed = get(apiBaseUri, "/api/query?id_list=" + id, 100_000);
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            var document =
                    factory.newDocumentBuilder()
                            .parse(new InputSource(new java.io.ByteArrayInputStream(feed)));
            NodeList entries = document.getElementsByTagName("entry");
            if (entries.getLength() != 1) return null;
            NodeList ids = ((Element) entries.item(0)).getElementsByTagName("id");
            if (ids.getLength() != 1) return null;
            String resolved =
                    ids.item(0).getTextContent().replaceFirst("^https?://arxiv\\.org/abs/", "");
            return VERSIONED_ID.matcher(resolved).matches()
                            && resolved.replaceFirst("v\\d+$", "")
                                    .equals(id.replaceFirst("v\\d+$", ""))
                    ? resolved
                    : null;
        } catch (PaperSourceTransientException failure) {
            throw failure;
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new PaperSourceTransientException("arXiv rights lookup interrupted", failure);
        } catch (Exception failure) {
            return null;
        }
    }

    private String readLicense(String version) {
        try {
            String html =
                    new String(
                            get(webBaseUri, "/abs/" + version, 250_000),
                            java.nio.charset.StandardCharsets.UTF_8);
            Matcher match = LICENSE_LINK.matcher(html);
            return match.find() ? match.group(1) : null;
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new PaperSourceTransientException("arXiv rights lookup interrupted", failure);
        } catch (IOException failure) {
            return null;
        }
    }

    private byte[] get(URI endpoint, String path, int maxBytes)
            throws IOException, InterruptedException {
        HttpRequest request =
                HttpRequest.newBuilder(endpoint.resolve(path))
                        .timeout(Duration.ofSeconds(8))
                        .header("Accept", "application/atom+xml, text/html")
                        .GET()
                        .build();
        for (int attempt = 1; attempt <= 3; attempt++) {
            HttpResponse<java.io.InputStream> response;
            try {
                response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            } catch (IOException failure) {
                if (attempt == 3)
                    throw new PaperSourceTransientException(
                            "arXiv rights source unavailable", failure);
                pause(attempt);
                continue;
            }
            try (var body = response.body()) {
                if (response.statusCode() == 429 || response.statusCode() >= 500) {
                    if (attempt == 3)
                        throw new PaperSourceTransientException("arXiv rights source unavailable");
                } else {
                    if (response.statusCode() != 200)
                        throw new IOException("arXiv source unavailable");
                    byte[] bytes = body.readNBytes(maxBytes + 1);
                    if (bytes.length > maxBytes)
                        throw new IOException("arXiv source response too large");
                    return bytes;
                }
            }
            pause(attempt);
        }
        throw new IllegalStateException("arXiv rights retry exhausted");
    }

    private static String apiBaseUrl(String webBaseUrl) {
        URI endpoint = validatedEndpoint(webBaseUrl);
        return "https".equals(endpoint.getScheme()) && "arxiv.org".equals(endpoint.getHost())
                ? "https://export.arxiv.org"
                : webBaseUrl;
    }

    private static URI validatedEndpoint(String value) {
        URI endpoint = URI.create(value);
        if (endpoint.getHost() == null
                || !("https".equals(endpoint.getScheme())
                        || ("http".equals(endpoint.getScheme())
                                && "localhost".equals(endpoint.getHost())))) {
            throw new IllegalArgumentException("Invalid arXiv endpoint");
        }
        return endpoint;
    }

    private static void pause(int attempt) throws InterruptedException {
        Thread.sleep(100L * attempt);
    }

    private static String classifyLicense(String url) {
        if (url == null) return null;
        return switch (url.replace("http://", "https://").replaceFirst("/$", "")) {
            case "https://creativecommons.org/licenses/by/4.0" -> "CC_BY";
            case "https://creativecommons.org/publicdomain/zero/1.0" -> "CC0";
            default -> null;
        };
    }

    private static String normalizeProviderLicense(String value) {
        if (value == null || value.isBlank()) return null;
        return switch (value.toUpperCase(java.util.Locale.ROOT).replaceAll("[^A-Z0-9]", "")) {
            case "CCBY", "CCBY40" -> "CC_BY";
            case "CC0", "CCZERO" -> "CC0";
            default -> "UNKNOWN";
        };
    }

    public record AllowedPdf(URI url, String arxivVersion, String license, String licenseUrl) {}
}
