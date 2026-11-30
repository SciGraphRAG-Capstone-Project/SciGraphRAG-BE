package com.scigraphrag.core.config.openapi;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles({"local", "test"})
class OpenApiIT {

    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:17.11-alpine3.24");

    @LocalServerPort private int port;

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.mail.host", () -> "localhost");
        registry.add("spring.mail.port", () -> "1025");
        registry.add("spring.mail.username", () -> "");
        registry.add("spring.mail.password", () -> "");
        registry.add("core.email.host", () -> "localhost");
        registry.add("core.email.port", () -> "1025");
        registry.add("core.email.username", () -> "");
        registry.add("core.email.password", () -> "");
        registry.add("core.email.from", () -> "no-reply@example.test");
        registry.add("core.openapi.origins", () -> "http://localhost:8080");
        registry.add("core.security.refresh-token-pepper", () -> "openapi-test-refresh-pepper");
        registry.add("core.security.otp-pepper", () -> "openapi-test-otp-pepper");
        registry.add(
                "core.security.google-client-id", () -> "openapi-test.apps.googleusercontent.com");
        registry.add("springdoc.api-docs.enabled", () -> "true");
        registry.add("springdoc.swagger-ui.enabled", () -> "true");
    }

    @Test
    void servesGeneratedOpenApiAndSwaggerUiWithoutBearerAuthentication() throws Exception {
        HttpClient client =
                HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build();

        HttpResponse<String> apiDocs = client.send(get("/v3/api-docs"), bodyHandler());
        HttpResponse<String> swaggerUi = client.send(get("/swagger-ui.html"), bodyHandler());

        assertThat(apiDocs.statusCode()).isEqualTo(200);
        assertThat(apiDocs.headers().firstValue("content-type").orElseThrow())
                .contains("application/json");
        assertThat(apiDocs.body())
                .contains(
                        "SciGraphRAG Core API",
                        "\"servers\":[{\"url\":\"/\"}]",
                        "bearerAuth",
                        "\"security\":[{\"bearerAuth\":[]}]",
                        "/api/v1/auth/login",
                        "/api/v1/auth/password-reset/request",
                        "/api/v1/auth/password-reset/confirm",
                        "/api/v1/auth/password/change",
                        "/api/v1/auth/logout-all",
                        "/api/v1/projects/{projectId}/activate",
                        "/api/v1/projects/{projectId}/archive",
                        "/api/v1/projects/{projectId}/unarchive",
                        "/api/v1/projects/{projectId}/restore",
                        "/api/v1/projects/{projectId}/permanent-delete",
                        "/api/v1/projects/{projectId}/invitations",
                        "/api/v1/project-invitations/{invitationToken}/accept",
                        "/api/v1/project-invitations/{invitationToken}/decline",
                        "/api/v1/projects/{projectId}/members",
                        "/api/v1/projects/{projectId}/members/me",
                        "/api/v1/projects/{projectId}/permissions",
                        "/api/v1/admin/users",
                        "/api/v1/admin/users/deleted",
                        "/api/v1/users/me",
                        "/api/v1/admin/users/{userId}/status",
                        "/api/v1/admin/users/{userId}/restore",
                        "/api/v1/admin/audit-events",
                        "/api/v1/admin/research-domains",
                        "/api/v1/admin/research-domains/{domainId}",
                        "/api/v1/admin/research-domains/{domainId}/status",
                        "/api/v1/admin/research-domains/{domainId}/ontology",
                        "/api/v1/admin/research-domains/{domainId}/ontology/releases",
                        "/api/v1/admin/research-domains/{domainId}/ontology/{releaseVersion}",
                        "/api/v1/admin/research-domains/{domainId}/ontology/{releaseVersion}/publish",
                        "/api/v1/admin/research-domains/{domainId}/ontology/{releaseVersion}/status",
                        "/api/v1/projects/{projectId}/ownership-transfers",
                        "/api/v1/projects/{projectId}/ownership-transfers/pending",
                        "/api/v1/ownership-transfers/{transferId}/accept",
                        "/api/v1/ownership-transfers/{transferId}/decline",
                        "/api/v1/ownership-transfers/{transferId}/cancel",
                        "/api/v1/projects/{projectId}/graph/query",
                        "/api/v1/projects/{projectId}/graph/entities/{entityId}/evidence",
                        "/api/v1/projects/{projectId}/graph/relations/{relationId}/evidence",
                        "/api/v1/projects/{projectId}/graph/qa",
                        "/api/v1/projects/{projectId}/graph/hidden-paths",
                        "/api/v1/projects/{projectId}/graph/hidden-paths/overview",
                        "/api/v1/projects/{projectId}/graph/assertions",
                        "/api/v1/projects/{projectId}/graph/curation-actions",
                        "/api/v1/projects/{projectId}/graph/curation-requests",
                        "/api/v1/projects/{projectId}/graph/curation-requests/{requestId}",
                        "/api/v1/projects/{projectId}/graph/curation-requests/{requestId}/decision",
                        "/api/v1/projects/{projectId}/graph-builds/{buildId}/activate",
                        "/api/v1/projects/{projectId}/papers/{paperId}/processing-versions",
                        "/api/v1/projects/{projectId}/papers/{paperId}/processing-versions/{versionId}",
                        "/api/v1/projects/{projectId}/findings",
                        "/api/v1/projects/{projectId}/findings/{findingId}");
        assertThat(swaggerUi.statusCode()).isEqualTo(200);
        assertThat(swaggerUi.body()).containsIgnoringCase("swagger");
    }

    private HttpRequest get(String path) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET().build();
    }

    private static HttpResponse.BodyHandler<String> bodyHandler() {
        return HttpResponse.BodyHandlers.ofString();
    }
}
