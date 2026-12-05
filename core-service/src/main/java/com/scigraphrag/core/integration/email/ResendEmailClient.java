package com.scigraphrag.core.integration.email;

import com.scigraphrag.core.config.email.CoreEmailProperties;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Component
@Profile("prod")
@ConditionalOnProperty(prefix = "core.email", name = "transport", havingValue = "resend")
public final class ResendEmailClient {
    private final CoreEmailProperties properties;
    private final RestClient client;

    @Autowired
    public ResendEmailClient(CoreEmailProperties properties) {
        this(properties, defaultClient());
    }

    ResendEmailClient(CoreEmailProperties properties, RestClient client) {
        this.properties = properties;
        this.client = client;
    }

    void send(String recipient, String subject, String text, String html) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("from", properties.from());
        body.put("to", List.of(recipient));
        body.put("subject", subject);
        body.put("text", text);
        if (html != null) body.put("html", html);
        try {
            client.post()
                    .uri("/emails")
                    .header("Authorization", "Bearer " + properties.resendApiKey())
                    .body(body)
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientResponseException exception) {
            throw new EmailDeliveryException(
                    "Resend rejected email with HTTP " + exception.getStatusCode().value());
        } catch (RestClientException exception) {
            throw new EmailDeliveryException("Resend email request failed");
        }
    }

    private static RestClient defaultClient() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5000);
        factory.setReadTimeout(10000);
        return RestClient.builder()
                .baseUrl("https://api.resend.com")
                .requestFactory(factory)
                .build();
    }

    public static final class EmailDeliveryException extends RuntimeException {
        EmailDeliveryException(String message) {
            super(message);
        }
    }
}
