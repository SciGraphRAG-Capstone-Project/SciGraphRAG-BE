package com.scigraphrag.core.config.openapi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.swagger.v3.oas.models.OpenAPI;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class LocalOpenApiConfigurationTest {

    @Test
    void documentationOriginsAcceptOnlyExactHttpOrigins() {
        assertThat(
                        new LocalDocumentationOrigin(
                                        "http://localhost:8080, https://localhost:8081")
                                .values())
                .containsExactly("http://localhost:8080", "https://localhost:8081");

        assertThatThrownBy(() -> new LocalDocumentationOrigin(List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        for (String invalid :
                List.of(
                        "ftp://localhost:8080",
                        "http://user@localhost:8080",
                        "http://localhost:8080/",
                        "http://localhost:8080?x=1",
                        "http://localhost:8080#fragment")) {
            assertThatThrownBy(() -> new LocalDocumentationOrigin(List.of(invalid)))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void exposesBearerDocumentationOnlyWhenLocalDocsAreEnabled() {
        localContext(true)
                .run(
                        context -> {
                            assertThat(context).hasSingleBean(OpenAPI.class);
                            OpenAPI openApi = context.getBean(OpenAPI.class);
                            assertThat(openApi.getInfo().getTitle())
                                    .isEqualTo("SciGraphRAG Core API");
                            assertThat(openApi.getServers())
                                    .singleElement()
                                    .satisfies(
                                            server -> assertThat(server.getUrl()).isEqualTo("/"));
                            assertThat(openApi.getComponents().getSecuritySchemes())
                                    .containsKey(LocalOpenApiConfiguration.BEARER_AUTH);
                            assertThat(
                                            openApi.getComponents()
                                                    .getSecuritySchemes()
                                                    .get(LocalOpenApiConfiguration.BEARER_AUTH)
                                                    .getScheme())
                                    .isEqualTo("bearer");
                            assertThat(openApi.getSecurity())
                                    .singleElement()
                                    .satisfies(
                                            requirement ->
                                                    assertThat(requirement)
                                                            .containsKey(
                                                                    LocalOpenApiConfiguration
                                                                            .BEARER_AUTH));
                        });
    }

    @Test
    void doesNotCreateDocumentationConfigurationWhenDisabledOrInProduction() {
        localContext(false).run(context -> assertThat(context).doesNotHaveBean(OpenAPI.class));
        profileContext("prod", true)
                .run(context -> assertThat(context).doesNotHaveBean(OpenAPI.class));
    }

    private static ApplicationContextRunner localContext(boolean enabled) {
        return profileContext("local", enabled);
    }

    private static ApplicationContextRunner profileContext(String profile, boolean enabled) {
        return new ApplicationContextRunner()
                .withInitializer(context -> context.getEnvironment().setActiveProfiles(profile))
                .withPropertyValues("springdoc.api-docs.enabled=" + enabled)
                .withPropertyValues("core.openapi.origins=http://localhost:8080")
                .withUserConfiguration(LocalOpenApiConfiguration.class);
    }
}
