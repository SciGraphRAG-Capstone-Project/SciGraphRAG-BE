package com.scigraphrag.core.modules.billing.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scigraphrag.core.modules.audit.service.AuditService;
import com.scigraphrag.core.modules.billing.repository.CreditLedgerJpaRepository;
import com.scigraphrag.core.modules.billing.repository.CreditWalletJpaRepository;
import com.scigraphrag.core.modules.billing.repository.UsageEventJpaRepository;
import com.scigraphrag.core.modules.billing.service.impl.CreditServiceImpl;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class CreditServiceTest {
    @Mock private CreditWalletJpaRepository wallets;
    @Mock private CreditLedgerJpaRepository ledger;
    @Mock private UsageEventJpaRepository usageEvents;
    @Mock private AuditService audit;

    private CreditService service;

    @BeforeEach
    void setUp() {
        service = new CreditServiceImpl(wallets, ledger, usageEvents, audit, Clock.systemUTC());
    }

    @Test
    void rejectsMissingFractionalAndNonPositiveGrantsBeforePersistence() {
        UUID userId = UUID.randomUUID();
        UUID referenceId = UUID.randomUUID();

        assertInvalid(() -> service.grant(userId, null, referenceId, "missing"));
        assertInvalid(
                () -> service.grant(userId, new BigDecimal("1.5"), referenceId, "fractional"));
        assertInvalid(() -> service.grant(userId, BigDecimal.ZERO, referenceId, "zero"));
        assertInvalid(
                () -> service.grant(userId, BigDecimal.ONE.negate(), referenceId, "negative"));
    }

    @Test
    void rejectsZeroCorrectionAndNegativeUsageAmountsBeforePersistence() {
        UUID id = UUID.randomUUID();
        assertInvalid(() -> service.correct(id, id, BigDecimal.ZERO, id, "correction", "reason"));
        assertInvalid(
                () ->
                        service.reserveUsage(
                                new CreditService.UsageReservation(
                                        id,
                                        id,
                                        id,
                                        id,
                                        id,
                                        BigDecimal.ONE.negate(),
                                        "reservation")));
        assertInvalid(() -> service.settleUsage(id, BigDecimal.ONE.negate(), "settlement"));
    }

    private void assertInvalid(Runnable action) {
        assertThatThrownBy(action::run).isInstanceOf(IllegalArgumentException.class);
    }
}
