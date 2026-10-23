package com.scigraphrag.core.integration.payment.payos;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.scigraphrag.core.config.payment.PayosProperties;
import com.scigraphrag.core.modules.billing.dto.request.PayosWebhookRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class PayosWebhookVerifier {
    private static final int MAX_WEBHOOK_BYTES = 65_536;
    private static final String SUCCESS_CODE = "00";

    private final ObjectMapper objectMapper;
    private final PayosProperties properties;

    public VerifiedWebhook verify(byte[] rawBody) {
        String payloadHash = sha256(rawBody == null ? new byte[0] : rawBody);
        if (rawBody == null || rawBody.length == 0 || rawBody.length > MAX_WEBHOOK_BYTES) {
            throw invalid(false, payloadHash, "<unavailable>", "PayOS webhook body is invalid");
        }

        PayosWebhookRequest request;
        try {
            request = objectMapper.readValue(rawBody, PayosWebhookRequest.class);
        } catch (IOException exception) {
            throw invalid(false, payloadHash, "<unavailable>", "PayOS webhook body is malformed");
        }
        String signature = safeSignature(request.signature());
        if (request.data() == null || !request.data().isObject()) {
            throw invalid(false, payloadHash, signature, "PayOS webhook data is missing");
        }
        boolean validSignature;
        try {
            validSignature = isValidSignature(request.data(), request.signature());
        } catch (IllegalArgumentException exception) {
            throw invalid(false, payloadHash, signature, "PayOS webhook data is invalid");
        }
        if (!validSignature) {
            throw invalid(true, payloadHash, signature, "PayOS webhook signature is invalid");
        }

        JsonNode data = request.data();
        long orderCode;
        long amount;
        String reference;
        String currency;
        String paymentLinkId;
        String dataCode;
        try {
            orderCode = positiveLong(data, "orderCode");
            amount = nonNegativeLong(data, "amount");
            reference = requiredText(data, "reference", 300);
            currency = requiredText(data, "currency", 3);
            paymentLinkId = requiredText(data, "paymentLinkId", 300);
            dataCode = requiredText(data, "code", 50);
        } catch (IllegalArgumentException exception) {
            throw invalid(false, payloadHash, signature, "PayOS webhook data is invalid");
        }
        boolean successful =
                SUCCESS_CODE.equals(request.code())
                        && Boolean.TRUE.equals(request.success())
                        && SUCCESS_CODE.equals(dataCode);
        return new VerifiedWebhook(
                Long.toString(orderCode),
                amount,
                currency,
                paymentLinkId,
                reference,
                payloadHash,
                signature,
                successful);
    }

    private boolean isValidSignature(JsonNode data, String suppliedSignature) {
        if (suppliedSignature == null || !suppliedSignature.matches("(?i)^[0-9a-f]{64}$")) {
            return false;
        }
        byte[] supplied;
        try {
            supplied = HexFormat.of().parseHex(suppliedSignature);
        } catch (IllegalArgumentException exception) {
            return false;
        }
        return MessageDigest.isEqual(hmac(canonicalData(data)), supplied);
    }

    private String canonicalData(JsonNode data) {
        List<String> names = new ArrayList<>();
        data.fieldNames().forEachRemaining(names::add);
        names.sort(String::compareTo);
        List<String> fields = new ArrayList<>(names.size());
        for (String name : names) {
            fields.add(name + "=" + canonicalValue(data.get(name)));
        }
        return String.join("&", fields);
    }

    private String canonicalValue(JsonNode value) {
        if (value == null || value.isNull()) return "";
        if (value.isTextual()
                && ("null".equals(value.textValue()) || "undefined".equals(value.textValue()))) {
            return "";
        }
        if (value.isContainerNode()) {
            try {
                return objectMapper.writeValueAsString(sortedCopy(value));
            } catch (JsonProcessingException exception) {
                throw new IllegalArgumentException("PayOS webhook data cannot be canonicalized");
            }
        }
        return value.asText();
    }

    private JsonNode sortedCopy(JsonNode value) {
        if (value.isObject()) {
            ObjectNode result = objectMapper.createObjectNode();
            List<String> names = new ArrayList<>();
            value.fieldNames().forEachRemaining(names::add);
            names.sort(String::compareTo);
            names.forEach(name -> result.set(name, sortedCopy(value.get(name))));
            return result;
        }
        if (value.isArray()) {
            ArrayNode result = objectMapper.createArrayNode();
            value.forEach(item -> result.add(sortedCopy(item)));
            return result;
        }
        return value;
    }

    private byte[] hmac(String canonicalData) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(
                    new SecretKeySpec(
                            properties.checksumKey().getBytes(StandardCharsets.UTF_8),
                            "HmacSHA256"));
            return mac.doFinal(canonicalData.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("HMAC-SHA256 is unavailable", exception);
        }
    }

    private long positiveLong(JsonNode data, String field) {
        long value = requiredLong(data, field);
        if (value <= 0) throw invalidData(field);
        return value;
    }

    private long nonNegativeLong(JsonNode data, String field) {
        long value = requiredLong(data, field);
        if (value < 0) throw invalidData(field);
        return value;
    }

    private long requiredLong(JsonNode data, String field) {
        JsonNode value = data.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToLong()) {
            throw invalidData(field);
        }
        return value.longValue();
    }

    private String requiredText(JsonNode data, String field, int maxLength) {
        JsonNode value = data.get(field);
        if (value == null || !value.isTextual()) throw invalidData(field);
        String text = value.textValue();
        if (text == null || text.isBlank() || text.length() > maxLength) throw invalidData(field);
        return text;
    }

    private IllegalArgumentException invalidData(String field) {
        return new IllegalArgumentException("PayOS webhook field is invalid: " + field);
    }

    private String safeSignature(String signature) {
        return signature != null && signature.matches("(?i)^[0-9a-f]{64}$")
                ? signature.toLowerCase()
                : "<invalid>";
    }

    private String sha256(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private InvalidWebhookException invalid(
            boolean signatureFailure, String payloadHash, String signature, String message) {
        return new InvalidWebhookException(signatureFailure, payloadHash, signature, message);
    }

    public record VerifiedWebhook(
            String orderCode,
            long amount,
            String currency,
            String paymentLinkId,
            String providerEventId,
            String payloadHash,
            String signature,
            boolean successful) {}

    public static final class InvalidWebhookException extends RuntimeException {
        private final boolean signatureFailure;
        private final String payloadHash;
        private final String signature;

        InvalidWebhookException(
                boolean signatureFailure, String payloadHash, String signature, String message) {
            super(message);
            this.signatureFailure = signatureFailure;
            this.payloadHash = payloadHash;
            this.signature = signature;
        }

        public boolean signatureFailure() {
            return signatureFailure;
        }

        public String payloadHash() {
            return payloadHash;
        }

        public String signature() {
            return signature;
        }
    }
}
