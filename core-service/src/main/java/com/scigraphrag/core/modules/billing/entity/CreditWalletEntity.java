package com.scigraphrag.core.modules.billing.entity;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.springframework.http.HttpStatus;

@Entity
@Table(name = "credit_wallets")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CreditWalletEntity {
    @Id private UUID id;

    @Column(name = "user_id", nullable = false, unique = true)
    private UUID userId;

    @Column(name = "available_balance", nullable = false, precision = 19, scale = 4)
    private BigDecimal availableBalance;

    @Column(name = "reserved_balance", nullable = false, precision = 19, scale = 4)
    private BigDecimal reservedBalance;

    @Version
    @Column(nullable = false)
    private long version;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public void grant(BigDecimal amount, Instant now) {
        requirePositive(amount);
        availableBalance = availableBalance.add(amount);
        updatedAt = now;
    }

    public void reserve(BigDecimal amount, Instant now) {
        requireNonNegative(amount);
        requireAvailable(amount);
        availableBalance = availableBalance.subtract(amount);
        reservedBalance = reservedBalance.add(amount);
        updatedAt = now;
    }

    public void settle(BigDecimal reservedAmount, BigDecimal actualAmount, Instant now) {
        requireNonNegative(reservedAmount);
        requireNonNegative(actualAmount);
        if (reservedBalance.compareTo(reservedAmount) < 0) {
            throw stateConflict("Wallet reserved balance is inconsistent");
        }
        BigDecimal extra = actualAmount.subtract(reservedAmount);
        if (extra.signum() > 0) requireAvailable(extra);
        reservedBalance = reservedBalance.subtract(reservedAmount);
        if (extra.signum() > 0) {
            availableBalance = availableBalance.subtract(extra);
        } else {
            availableBalance = availableBalance.add(extra.negate());
        }
        updatedAt = now;
    }

    public void release(BigDecimal amount, Instant now) {
        requireNonNegative(amount);
        if (reservedBalance.compareTo(amount) < 0) {
            throw stateConflict("Wallet reserved balance is inconsistent");
        }
        reservedBalance = reservedBalance.subtract(amount);
        availableBalance = availableBalance.add(amount);
        updatedAt = now;
    }

    public void correct(BigDecimal amount, Instant now) {
        if (amount == null || amount.signum() == 0) {
            throw new IllegalArgumentException("Correction amount must be non-zero");
        }
        if (availableBalance.add(amount).signum() < 0) {
            throw insufficient();
        }
        availableBalance = availableBalance.add(amount);
        updatedAt = now;
    }

    private void requireAvailable(BigDecimal amount) {
        if (availableBalance.compareTo(amount) < 0) throw insufficient();
    }

    private void requirePositive(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) {
            throw new IllegalArgumentException("Credit amount must be positive");
        }
    }

    private void requireNonNegative(BigDecimal amount) {
        if (amount == null || amount.signum() < 0) {
            throw new IllegalArgumentException("Credit amount must be non-negative");
        }
    }

    private ApiException insufficient() {
        return new ApiException(
                HttpStatus.PAYMENT_REQUIRED,
                ErrorCode.INSUFFICIENT_CREDITS,
                "Project Owner has insufficient AI Credits");
    }

    private ApiException stateConflict(String message) {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.INVALID_STATE_TRANSITION, message);
    }
}
