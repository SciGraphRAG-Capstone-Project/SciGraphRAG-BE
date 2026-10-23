package com.scigraphrag.core.integration.payment.payos;

import com.scigraphrag.core.config.payment.PayosProperties;
import com.scigraphrag.core.integration.payment.PaymentProviderException;
import com.scigraphrag.core.integration.payment.PaymentProviderPort;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
public class PayosPaymentProviderAdapter implements PaymentProviderPort {
    private static final String SUCCESS_CODE = "00";
    private static final String EXPECTED_STATUS = "PENDING";

    private final RestClient client;
    private final PayosProperties properties;

    public PayosPaymentProviderAdapter(
            @Qualifier("payosRestClient") RestClient client, PayosProperties properties) {
        this.client = client;
        this.properties = properties;
    }

    @Override
    public CheckoutResult createCheckout(CheckoutCommand command) {
        PayosCreateRequest request =
                new PayosCreateRequest(
                        command.orderCode(),
                        command.amount(),
                        command.description(),
                        command.cancelUrl().toString(),
                        command.returnUrl().toString(),
                        command.expiresAt().getEpochSecond(),
                        signature(command));
        try {
            PayosCreateResponse response =
                    client.post()
                            .uri("/v2/payment-requests")
                            .body(request)
                            .retrieve()
                            .body(PayosCreateResponse.class);
            return validate(response, command);
        } catch (RestClientException exception) {
            throw new PaymentProviderException("PayOS checkout request failed", exception);
        }
    }

    private CheckoutResult validate(PayosCreateResponse response, CheckoutCommand command) {
        if (response == null
                || !SUCCESS_CODE.equals(response.code())
                || response.data() == null
                || response.data().orderCode() != command.orderCode()
                || response.data().amount() != command.amount()
                || !EXPECTED_STATUS.equals(response.data().status())
                || response.data().paymentLinkId() == null
                || response.data().paymentLinkId().isBlank()
                || response.data().checkoutUrl() == null) {
            throw new PaymentProviderException("PayOS returned an invalid checkout response");
        }
        URI checkoutUrl;
        try {
            checkoutUrl = URI.create(response.data().checkoutUrl());
        } catch (IllegalArgumentException exception) {
            throw new PaymentProviderException(
                    "PayOS returned an invalid checkout response", exception);
        }
        if (!checkoutUrl.isAbsolute() || !"https".equalsIgnoreCase(checkoutUrl.getScheme())) {
            throw new PaymentProviderException("PayOS returned an invalid checkout response");
        }
        return new CheckoutResult(
                response.data().orderCode(),
                response.data().amount(),
                response.data().status(),
                response.data().paymentLinkId(),
                checkoutUrl);
    }

    private String signature(CheckoutCommand command) {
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
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(
                    new SecretKeySpec(
                            properties.checksumKey().getBytes(StandardCharsets.UTF_8),
                            "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("HMAC-SHA256 is unavailable", exception);
        }
    }

    record PayosCreateRequest(
            long orderCode,
            long amount,
            String description,
            String cancelUrl,
            String returnUrl,
            long expiredAt,
            String signature) {}

    record PayosCreateResponse(String code, String desc, PayosCheckoutData data) {}

    record PayosCheckoutData(
            long orderCode, long amount, String status, String paymentLinkId, String checkoutUrl) {}
}
