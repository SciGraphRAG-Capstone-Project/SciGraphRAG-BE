package com.scigraphrag.core.integration.payment.payos;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.scigraphrag.core.config.payment.PayosProperties;
import com.scigraphrag.core.integration.payment.PaymentProviderException;
import com.scigraphrag.core.integration.payment.PaymentProviderPort;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

class PayosPaymentProviderAdapterTest {
    private static final String CHECKSUM_KEY = "test-only-checksum-key";
    private WireMockServer server;
    private PayosPaymentProviderAdapter adapter;

    @BeforeEach
    void setUp() {
        server = new WireMockServer(0);
        server.start();
        WireMock.configureFor("127.0.0.1", server.port());
        PayosProperties properties =
                new PayosProperties(
                        URI.create(server.baseUrl()),
                        "test-client-id",
                        "test-api-key",
                        CHECKSUM_KEY,
                        Duration.ofMinutes(15),
                        Duration.ofSeconds(1),
                        Duration.ofSeconds(2));
        RestClient client =
                RestClient.builder()
                        .baseUrl(server.baseUrl())
                        .requestFactory(
                                new JdkClientHttpRequestFactory(
                                        HttpClient.newBuilder()
                                                .version(HttpClient.Version.HTTP_1_1)
                                                .build()))
                        .defaultHeader("x-client-id", properties.clientId())
                        .defaultHeader("x-api-key", properties.apiKey())
                        .build();
        adapter = new PayosPaymentProviderAdapter(client, properties);
    }

    @AfterEach
    void tearDown() {
        server.stop();
    }

    @Test
    void sendsSignedProtocolRequestAndValidatesResponseIdentity() throws Exception {
        PaymentProviderPort.CheckoutCommand command = command();
        String signature = signature(command);
        stubFor(
                com.github.tomakehurst.wiremock.client.WireMock.post("/v2/payment-requests")
                        .willReturn(
                                aResponse()
                                        .withHeader("Content-Type", "application/json")
                                        .withBody(
                                                """
                                                {"code":"00","desc":"success","data":{"orderCode":123456,"amount":99000,"status":"PENDING","paymentLinkId":"link-123","checkoutUrl":"https://pay.payos.vn/web/link-123"}}
                                                """)));

        PaymentProviderPort.CheckoutResult result = adapter.createCheckout(command);

        assertThat(result.providerReference()).isEqualTo("link-123");
        assertThat(result.checkoutUrl()).isEqualTo(URI.create("https://pay.payos.vn/web/link-123"));
        verify(
                postRequestedFor(urlEqualTo("/v2/payment-requests"))
                        .withHeader("x-client-id", equalTo("test-client-id"))
                        .withHeader("x-api-key", equalTo("test-api-key"))
                        .withRequestBody(
                                equalToJson(
                                        """
                                        {"orderCode":123456,"amount":99000,"description":"SCIGRAPHRAG 123456","cancelUrl":"https://app.example.test/payment/cancel","returnUrl":"https://app.example.test/payment/success","expiredAt":%d,"signature":"%s"}
                                        """
                                                .formatted(
                                                        command.expiresAt().getEpochSecond(),
                                                        signature))));
    }

    @Test
    void rejectsMalformedOrMismatchedProviderResponse() {
        stubFor(
                com.github.tomakehurst.wiremock.client.WireMock.post("/v2/payment-requests")
                        .willReturn(
                                aResponse()
                                        .withHeader("Content-Type", "application/json")
                                        .withBody(
                                                """
                                                {"code":"00","data":{"orderCode":999,"amount":99000,"status":"PENDING","paymentLinkId":"link","checkoutUrl":"https://pay.payos.vn/web/link"}}
                                                """)));

        assertThatThrownBy(() -> adapter.createCheckout(command()))
                .isInstanceOf(PaymentProviderException.class)
                .hasMessage("PayOS returned an invalid checkout response");
    }

    private PaymentProviderPort.CheckoutCommand command() {
        return new PaymentProviderPort.CheckoutCommand(
                123456,
                99000,
                "SCIGRAPHRAG 123456",
                URI.create("https://app.example.test/payment/success"),
                URI.create("https://app.example.test/payment/cancel"),
                Instant.parse("2026-10-22T01:15:00Z"));
    }

    private String signature(PaymentProviderPort.CheckoutCommand command) throws Exception {
        String data =
                "amount="
                        + command.amount()
                        + "&cancelUrl="
                        + command.cancelUrl()
                        + "&description="
                        + command.description()
                        + "&orderCode="
                        + command.orderCode()
                        + "&returnUrl="
                        + command.returnUrl();
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(CHECKSUM_KEY.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
    }
}
