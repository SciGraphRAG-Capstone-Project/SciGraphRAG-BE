package com.scigraphrag.core.modules.billing.service;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import java.math.BigDecimal;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class WalletConcurrencyService {

    private final JdbcTemplate jdbcTemplate;

    @Transactional
    public int reserveWallet(UUID walletId, BigDecimal amount, long expectedVersion) {
        int updated =
                jdbcTemplate.update(
                        "UPDATE credit_wallets SET available_balance = available_balance - ?, reserved_balance = reserved_balance + ?, version = version + 1, updated_at = now() WHERE id = ? AND version = ? AND available_balance >= ?",
                        amount,
                        amount,
                        walletId,
                        expectedVersion,
                        amount);
        if (updated != 1) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.INVALID_STATE_TRANSITION,
                    "Wallet reservation conflicted");
        }
        return updated;
    }
}
