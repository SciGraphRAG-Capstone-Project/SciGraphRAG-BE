package com.scigraphrag.core.integration.email;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.scigraphrag.core.config.email.CoreEmailProperties;
import com.scigraphrag.core.modules.identity.otp.OtpPurpose;
import com.scigraphrag.core.support.SecurityTestProperties;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

class ResendEmailDeliveryTest {
    private WireMockServer server;
    private ResendEmailClient client;

    @BeforeEach
    void setUp() {
        server = new WireMockServer(options().dynamicPort());
        server.start();
        CoreEmailProperties properties =
                new CoreEmailProperties(
                        "resend",
                        null,
                        null,
                        null,
                        null,
                        false,
                        "no-reply@example.test",
                        "test-key",
                        server.baseUrl());
        client = new ResendEmailClient(properties, RestClient.builder());
        server.stubFor(post(urlEqualTo("/emails")).willReturn(aResponse().withStatus(200)));
    }

    @AfterEach
    void tearDown() {
        server.stop();
    }

    @Test
    void sendsVerificationOtpUsingHttpsApi() {
        new ResendOtpDeliveryAdapter(client, SecurityTestProperties.authPolicy())
                .deliver("reader@example.test", OtpPurpose.REGISTRATION, "123456");

        server.verify(
                postRequestedFor(urlEqualTo("/emails"))
                        .withHeader("Authorization", equalTo("Bearer test-key"))
                        .withRequestBody(
                                matchingJsonPath("$.from", equalTo("no-reply@example.test")))
                        .withRequestBody(
                                matchingJsonPath("$.to[0]", equalTo("reader@example.test")))
                        .withRequestBody(
                                matchingJsonPath(
                                        "$.subject", equalTo("SciGraphRAG email verification")))
                        .withRequestBody(matchingJsonPath("$.text", containing("123456"))));
    }

    @Test
    void sendsInvitationWithLinkAndPlainText() {
        new ResendInvitationDeliveryAdapter(
                        client,
                        SecurityTestProperties.security("https://sci-graph-rag-fe.vercel.app"))
                .deliver(
                        "invitee@example.test",
                        "invite-token",
                        Instant.parse("2026-12-06T00:00:00Z"));

        server.verify(
                postRequestedFor(urlEqualTo("/emails"))
                        .withRequestBody(
                                matchingJsonPath(
                                        "$.text",
                                        containing(
                                                "https://sci-graph-rag-fe.vercel.app/project-invitations/invite-token")))
                        .withRequestBody(
                                matchingJsonPath("$.html", containing("View invitation"))));
    }

    @Test
    void sendsPasswordResetOtpWithDistinctSubject() {
        new ResendOtpDeliveryAdapter(client, SecurityTestProperties.authPolicy())
                .deliver("reader@example.test", OtpPurpose.PASSWORD_RESET, "654321");

        server.verify(
                postRequestedFor(urlEqualTo("/emails"))
                        .withRequestBody(
                                matchingJsonPath(
                                        "$.subject", equalTo("SciGraphRAG password reset")))
                        .withRequestBody(
                                matchingJsonPath(
                                        "$.text", containing("password reset code is 654321"))));
    }

    @Test
    void doesNotLeakProviderResponseWhenRejected() {
        server.resetAll();
        server.stubFor(
                post(urlEqualTo("/emails"))
                        .willReturn(
                                aResponse().withStatus(403).withBody("private provider response")));

        assertThatThrownBy(() -> client.send("reader@example.test", "Subject", "Body", null))
                .isInstanceOf(ResendEmailClient.EmailDeliveryException.class)
                .hasMessage("Resend rejected email with HTTP 403")
                .hasNoCause();
    }

    @Test
    void reportsConnectionFailureWithoutLeakingRecipient() {
        server.stop();

        assertThatThrownBy(() -> client.send("reader@example.test", "Subject", "Body", null))
                .isInstanceOf(ResendEmailClient.EmailDeliveryException.class)
                .hasMessage("Resend email request failed");
    }

    @Test
    void validatesResendKeyWithoutSmtpCredentials() {
        assertThat(
                        new CoreEmailProperties(
                                        "resend",
                                        null,
                                        null,
                                        null,
                                        null,
                                        false,
                                        "no-reply@example.test",
                                        "test-key",
                                        null)
                                .isCredentialConfigurationValid())
                .isTrue();
        assertThat(
                        new CoreEmailProperties(
                                        "resend",
                                        null,
                                        null,
                                        null,
                                        null,
                                        false,
                                        "no-reply@example.test",
                                        null,
                                        null)
                                .isCredentialConfigurationValid())
                .isFalse();
    }

    @Test
    void validatesSmtpAndRejectsUnknownTransport() {
        assertThat(
                        new CoreEmailProperties(
                                        null,
                                        "smtp.example.test",
                                        587,
                                        "user",
                                        "password",
                                        true,
                                        "no-reply@example.test",
                                        null,
                                        null)
                                .isCredentialConfigurationValid())
                .isTrue();
        assertThat(
                        new CoreEmailProperties(
                                        "smtp",
                                        "smtp.example.test",
                                        587,
                                        null,
                                        null,
                                        false,
                                        "no-reply@example.test",
                                        null,
                                        null)
                                .isCredentialConfigurationValid())
                .isTrue();
        assertThat(
                        new CoreEmailProperties(
                                        "smtp",
                                        "smtp.example.test",
                                        587,
                                        null,
                                        "password",
                                        true,
                                        "no-reply@example.test",
                                        null,
                                        null)
                                .isCredentialConfigurationValid())
                .isFalse();
        assertThat(
                        new CoreEmailProperties(
                                        "smtp",
                                        "smtp.example.test",
                                        587,
                                        "user",
                                        null,
                                        true,
                                        "no-reply@example.test",
                                        null,
                                        null)
                                .isCredentialConfigurationValid())
                .isFalse();
        assertThat(
                        new CoreEmailProperties(
                                        "smtp",
                                        null,
                                        587,
                                        "user",
                                        "password",
                                        true,
                                        "no-reply@example.test",
                                        null,
                                        null)
                                .isCredentialConfigurationValid())
                .isFalse();
        assertThat(
                        new CoreEmailProperties(
                                        "smtp",
                                        "smtp.example.test",
                                        null,
                                        "user",
                                        "password",
                                        true,
                                        "no-reply@example.test",
                                        null,
                                        null)
                                .isCredentialConfigurationValid())
                .isFalse();
        assertThat(
                        new CoreEmailProperties(
                                        "smtp",
                                        "smtp.example.test",
                                        0,
                                        "user",
                                        "password",
                                        true,
                                        "no-reply@example.test",
                                        null,
                                        null)
                                .isCredentialConfigurationValid())
                .isFalse();
        assertThat(
                        new CoreEmailProperties(
                                        "smtp",
                                        "smtp.example.test",
                                        65536,
                                        "user",
                                        "password",
                                        true,
                                        "no-reply@example.test",
                                        null,
                                        null)
                                .isCredentialConfigurationValid())
                .isFalse();
        assertThat(
                        new CoreEmailProperties(
                                        "other",
                                        "smtp.example.test",
                                        587,
                                        "user",
                                        "password",
                                        true,
                                        "no-reply@example.test",
                                        null,
                                        null)
                                .isCredentialConfigurationValid())
                .isFalse();
    }
}
