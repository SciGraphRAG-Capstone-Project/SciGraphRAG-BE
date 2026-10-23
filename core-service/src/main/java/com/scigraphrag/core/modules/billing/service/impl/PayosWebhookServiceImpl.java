package com.scigraphrag.core.modules.billing.service.impl;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.integration.payment.payos.PayosWebhookVerifier;
import com.scigraphrag.core.integration.payment.payos.PayosWebhookVerifier.InvalidWebhookException;
import com.scigraphrag.core.integration.payment.payos.PayosWebhookVerifier.VerifiedWebhook;
import com.scigraphrag.core.modules.billing.service.PayosWebhookService;
import com.scigraphrag.core.modules.billing.service.WebhookPersistenceService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class PayosWebhookServiceImpl implements PayosWebhookService {
    private final PayosWebhookVerifier verifier;
    private final WebhookPersistenceService persistence;

    @Override
    public void receive(byte[] rawBody) {
        VerifiedWebhook webhook;
        try {
            webhook = verifier.verify(rawBody);
        } catch (InvalidWebhookException exception) {
            persistence.recordRejected(
                    exception.payloadHash(), exception.signature(), exception.getMessage());
            throw new ApiException(
                    exception.signatureFailure() ? HttpStatus.UNAUTHORIZED : HttpStatus.BAD_REQUEST,
                    exception.signatureFailure()
                            ? ErrorCode.PAYMENT_SIGNATURE_INVALID
                            : ErrorCode.MALFORMED_REQUEST,
                    exception.getMessage());
        } catch (IllegalArgumentException exception) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    ErrorCode.MALFORMED_REQUEST,
                    "PayOS webhook body is invalid");
        }

        WebhookPersistenceService.ApplyResult result = persistence.apply(webhook);
        if (!result.accepted()) {
            throw new ApiException(HttpStatus.CONFLICT, result.errorCode(), result.message());
        }
    }
}
