package com.scigraphrag.core.integration.payment.payos;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.config.payment.PayosProperties;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PayosWebhookVerifierTest {
    private static final String CHECKSUM_KEY = "test-only-checksum-key";
    private PayosWebhookVerifier verifier;

    @BeforeEach
    void setUp() {
        verifier =
                new PayosWebhookVerifier(
                        new ObjectMapper(),
                        new PayosProperties(
                                URI.create("https://api-merchant.payos.vn"),
                                "test-client-id",
                                "test-api-key",
                                CHECKSUM_KEY,
                                Duration.ofMinutes(15),
                                Duration.ofSeconds(1),
                                Duration.ofSeconds(2)));
    }

    @Test
    void verifiesBodySignatureAgainstAlphabeticallyCanonicalizedData() throws Exception {
        String canonical =
                "amount=99000&code=00&currency=VND&desc=Success&description=SCIGRAPHRAG&orderCode=123456&paymentLinkId=link-123&reference=bank-ref-1";
        String body = body(99000, "bank-ref-1", signature(canonical));

        var verified = verifier.verify(body.getBytes(StandardCharsets.UTF_8));

        assertThat(verified.orderCode()).isEqualTo("123456");
        assertThat(verified.amount()).isEqualTo(99000);
        assertThat(verified.currency()).isEqualTo("VND");
        assertThat(verified.paymentLinkId()).isEqualTo("link-123");
        assertThat(verified.providerEventId()).isEqualTo("bank-ref-1");
        assertThat(verified.successful()).isTrue();
        assertThat(verified.payloadHash()).hasSize(64);
    }

    @Test
    void rejectsInvalidSignatureMalformedBodyAndInvalidSignedData() throws Exception {
        assertThatThrownBy(
                        () ->
                                verifier.verify(
                                        body(99000, "bank-ref-1", "0".repeat(64))
                                                .getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(PayosWebhookVerifier.InvalidWebhookException.class)
                .satisfies(
                        failure ->
                                assertThat(
                                                ((PayosWebhookVerifier.InvalidWebhookException)
                                                                failure)
                                                        .signatureFailure())
                                        .isTrue());

        assertThatThrownBy(() -> verifier.verify("{".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(PayosWebhookVerifier.InvalidWebhookException.class)
                .hasMessage("PayOS webhook body is malformed");

        String incompleteCanonical =
                "amount=99000&code=00&currency=VND&desc=Success&description=SCIGRAPHRAG&orderCode=123456&paymentLinkId=link-123";
        String incomplete =
                """
                {"code":"00","desc":"success","success":true,"data":{"paymentLinkId":"link-123","amount":99000,"orderCode":123456,"description":"SCIGRAPHRAG","currency":"VND","code":"00","desc":"Success"},"signature":"%s"}
                """
                        .formatted(signature(incompleteCanonical));
        assertThatThrownBy(() -> verifier.verify(incomplete.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(PayosWebhookVerifier.InvalidWebhookException.class)
                .hasMessage("PayOS webhook data is invalid");
    }

    @Test
    void rejectsEmptyOversizedAndStructurallyInvalidBodies() throws Exception {
        assertThatThrownBy(() -> verifier.verify(null))
                .isInstanceOf(PayosWebhookVerifier.InvalidWebhookException.class)
                .hasMessage("PayOS webhook body is invalid");
        assertThatThrownBy(() -> verifier.verify(new byte[65_537]))
                .isInstanceOf(PayosWebhookVerifier.InvalidWebhookException.class)
                .hasMessage("PayOS webhook body is invalid");

        String missingData =
                """
                {"code":"00","desc":"success","success":true,"signature":"%s"}
                """
                        .formatted("0".repeat(64));
        assertThatThrownBy(() -> verifier.verify(missingData.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(PayosWebhookVerifier.InvalidWebhookException.class)
                .hasMessage("PayOS webhook data is missing");

        String canonical =
                "amount=99000&code=00&currency=VND&desc=Success&description=SCIGRAPHRAG&orderCode=0&paymentLinkId=link-123&reference=bank-ref-1";
        String zeroOrder = body(99000, "bank-ref-1", signature(canonical)).replace("123456", "0");
        assertThatThrownBy(() -> verifier.verify(zeroOrder.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(PayosWebhookVerifier.InvalidWebhookException.class)
                .hasMessage("PayOS webhook data is invalid");
    }

    @Test
    void preservesArrayOrderSortsNestedKeysAndNormalizesNullValues() throws Exception {
        String canonical =
                "amount=99000&code=00&currency=VND&desc=Success&description=SCIGRAPHRAG&items=[{\"a\":1,\"b\":2}]&nullable=&orderCode=123456&paymentLinkId=link-123&reference=bank-ref-1&sentinel=";
        String body =
                """
                {"code":"00","desc":"success","success":true,"data":{"sentinel":"null","reference":"bank-ref-1","paymentLinkId":"link-123","orderCode":123456,"nullable":null,"items":[{"b":2,"a":1}],"description":"SCIGRAPHRAG","desc":"Success","currency":"VND","code":"00","amount":99000},"signature":"%s"}
                """
                        .formatted(signature(canonical));

        assertThat(verifier.verify(body.getBytes(StandardCharsets.UTF_8)).successful()).isTrue();
    }

    @Test
    void treatsEveryProviderSuccessMarkerAsRequired() throws Exception {
        String canonical =
                "amount=99000&code=00&currency=VND&desc=Success&description=SCIGRAPHRAG&orderCode=123456&paymentLinkId=link-123&reference=bank-ref-1";
        String signature = signature(canonical);
        String valid = body(99000, "bank-ref-1", signature);

        assertThat(
                        verifier.verify(
                                        valid.replaceFirst("\"code\":\"00\"", "\"code\":\"01\"")
                                                .getBytes(StandardCharsets.UTF_8))
                                .successful())
                .isFalse();
        assertThat(
                        verifier.verify(
                                        valid.replace("\"success\":true", "\"success\":false")
                                                .getBytes(StandardCharsets.UTF_8))
                                .successful())
                .isFalse();

        String failedDataCanonical = canonical.replace("code=00", "code=01");
        String failedData =
                body(99000, "bank-ref-1", signature(failedDataCanonical))
                        .replace(
                                "\"currency\":\"VND\",\"code\":\"00\"",
                                "\"currency\":\"VND\",\"code\":\"01\"");
        assertThat(verifier.verify(failedData.getBytes(StandardCharsets.UTF_8)).successful())
                .isFalse();
    }

    private String body(long amount, String reference, String signature) {
        return """
                {"code":"00","desc":"success","success":true,"data":{"reference":"%s","paymentLinkId":"link-123","amount":%d,"orderCode":123456,"description":"SCIGRAPHRAG","currency":"VND","code":"00","desc":"Success"},"signature":"%s"}
                """
                .formatted(reference, amount, signature);
    }

    private String signature(String canonical) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(CHECKSUM_KEY.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
    }
}
