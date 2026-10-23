package com.scigraphrag.core.modules.billing.service.impl;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.config.payment.PayosProperties;
import com.scigraphrag.core.config.security.CoreSecurityProperties;
import com.scigraphrag.core.integration.payment.PaymentProviderException;
import com.scigraphrag.core.integration.payment.PaymentProviderPort;
import com.scigraphrag.core.modules.billing.enums.PaymentStatus;
import com.scigraphrag.core.modules.billing.service.PaymentPersistenceService;
import com.scigraphrag.core.modules.billing.service.PaymentService;
import com.scigraphrag.core.modules.billing.service.PlanService;
import com.scigraphrag.core.modules.identity.enums.UserStatus;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class PaymentServiceImpl implements PaymentService {
    private static final long MAX_SAFE_ORDER_CODE = 9_007_199_254_740_990L;

    private final PaymentPersistenceService persistence;
    private final PlanService plans;
    private final IdentityDirectoryService identities;
    private final PaymentProviderPort provider;
    private final PayosProperties payos;
    private final CoreSecurityProperties security;
    private final Clock clock;

    @Override
    public PaymentView createCheckout(UUID userId, String idempotencyKey, CheckoutDraft draft) {
        requireActiveUser(userId);
        requireTrustedRedirect(draft.returnUrl());
        requireTrustedRedirect(draft.cancelUrl());
        String requestHash = requestHash(draft);
        var existing = persistence.findIdempotent(userId, idempotencyKey, requestHash);
        if (existing.isPresent()) return existing.get();

        PlanService.PlanSelection plan = plans.selectPurchasableVersion(draft.planId());
        if (!"VND".equals(plan.currency())) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.PAYMENT_STATE_CONFLICT,
                    "Selected plan currency is not supported by PayOS");
        }
        long amount;
        try {
            amount = plan.priceAmount().longValueExact();
        } catch (ArithmeticException exception) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.PAYMENT_STATE_CONFLICT,
                    "Selected plan amount is not supported by PayOS");
        }
        UUID paymentId = deterministicPaymentId(userId, idempotencyKey);
        String orderCode = orderCode(paymentId);
        Instant expiresAt = clock.instant().plus(payos.checkoutLifetime());
        PaymentPersistenceService.PreparedPayment prepared =
                persistence.prepare(
                        paymentId, userId, idempotencyKey, requestHash, orderCode, expiresAt, plan);
        if (!prepared.providerCallRequired()) return prepared.payment();

        try {
            PaymentProviderPort.CheckoutResult result =
                    provider.createCheckout(
                            new PaymentProviderPort.CheckoutCommand(
                                    Long.parseLong(orderCode),
                                    amount,
                                    description(orderCode),
                                    draft.returnUrl(),
                                    draft.cancelUrl(),
                                    expiresAt));
            PaymentView payment = persistence.attachCheckout(paymentId, result);
            if (payment.status() == PaymentStatus.RECONCILIATION_REQUIRED) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        ErrorCode.PAYMENT_STATE_CONFLICT,
                        "Payment provider response did not match the pending payment");
            }
            return payment;
        } catch (PaymentProviderException exception) {
            persistence.requireReconciliation(paymentId, "PAYOS_CHECKOUT_UNCERTAIN");
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.PAYMENT_STATE_CONFLICT,
                    "Payment provider outcome requires reconciliation");
        }
    }

    private void requireActiveUser(UUID userId) {
        if (identities
                .findById(userId)
                .filter(user -> user.status() == UserStatus.ACTIVE)
                .isEmpty()) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN, ErrorCode.ACCESS_DENIED, "Active account is required");
        }
    }

    private void requireTrustedRedirect(URI value) {
        URI trusted = URI.create(security.webOrigin());
        if (value == null
                || !value.isAbsolute()
                || value.getUserInfo() != null
                || !sameOrigin(value, trusted)) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    ErrorCode.VALIDATION_ERROR,
                    "Payment redirect URL must use the trusted web origin");
        }
    }

    private boolean sameOrigin(URI candidate, URI trusted) {
        return candidate.getScheme().equalsIgnoreCase(trusted.getScheme())
                && candidate.getHost() != null
                && candidate.getHost().equalsIgnoreCase(trusted.getHost())
                && effectivePort(candidate) == effectivePort(trusted);
    }

    private int effectivePort(URI value) {
        if (value.getPort() >= 0) return value.getPort();
        return "https".equalsIgnoreCase(value.getScheme()) ? 443 : 80;
    }

    private String requestHash(CheckoutDraft draft) {
        return sha256Hex(draft.planId() + "\n" + draft.returnUrl() + "\n" + draft.cancelUrl());
    }

    private UUID deterministicPaymentId(UUID userId, String key) {
        byte[] hash = sha256((userId + ":payment:" + key).getBytes(StandardCharsets.UTF_8));
        ByteBuffer bytes = ByteBuffer.wrap(hash);
        long most = (bytes.getLong() & 0xffffffffffff0fffL) | 0x0000000000005000L;
        long least = (bytes.getLong() & 0x3fffffffffffffffL) | 0x8000000000000000L;
        return new UUID(most, least);
    }

    private String orderCode(UUID paymentId) {
        return Long.toString(
                Math.floorMod(paymentId.getMostSignificantBits(), MAX_SAFE_ORDER_CODE) + 1);
    }

    private String description(String orderCode) {
        String suffix =
                orderCode.length() <= 12 ? orderCode : orderCode.substring(orderCode.length() - 12);
        return "SCIGRAPHRAG " + suffix;
    }

    private String sha256Hex(String value) {
        return HexFormat.of().formatHex(sha256(value.getBytes(StandardCharsets.UTF_8)));
    }

    private byte[] sha256(byte[] value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
