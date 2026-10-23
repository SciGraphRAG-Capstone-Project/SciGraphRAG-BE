package com.scigraphrag.core.modules.billing.entity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class CreditWalletEntityTest {
    private static final Instant NOW = Instant.parse("2026-10-22T00:00:00Z");

    private CreditWalletEntity wallet;

    @BeforeEach
    void setUp() {
        wallet = new CreditWalletEntity();
        ReflectionTestUtils.setField(wallet, "id", UUID.randomUUID());
        ReflectionTestUtils.setField(wallet, "userId", UUID.randomUUID());
        ReflectionTestUtils.setField(wallet, "availableBalance", BigDecimal.TEN);
        ReflectionTestUtils.setField(wallet, "reservedBalance", BigDecimal.ZERO);
        ReflectionTestUtils.setField(wallet, "updatedAt", Instant.EPOCH);
    }

    @Test
    void grantRequiresAPositiveAmount() {
        assertThatThrownBy(() -> wallet.grant(null, NOW))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> wallet.grant(BigDecimal.ZERO, NOW))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> wallet.grant(BigDecimal.ONE.negate(), NOW))
                .isInstanceOf(IllegalArgumentException.class);

        wallet.grant(BigDecimal.valueOf(2), NOW);

        assertThat(wallet.getAvailableBalance()).isEqualByComparingTo("12");
        assertThat(wallet.getUpdatedAt()).isEqualTo(NOW);
    }

    @Test
    void reserveRejectsInvalidOrUnavailableAmounts() {
        assertThatThrownBy(() -> wallet.reserve(null, NOW))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> wallet.reserve(BigDecimal.ONE.negate(), NOW))
                .isInstanceOf(IllegalArgumentException.class);
        assertInsufficient(() -> wallet.reserve(BigDecimal.valueOf(11), NOW));

        wallet.reserve(BigDecimal.valueOf(4), NOW);

        assertThat(wallet.getAvailableBalance()).isEqualByComparingTo("6");
        assertThat(wallet.getReservedBalance()).isEqualByComparingTo("4");
    }

    @Test
    void settleHandlesExtraChargeAndUnusedReservation() {
        wallet.reserve(BigDecimal.valueOf(5), NOW);
        wallet.settle(BigDecimal.valueOf(5), BigDecimal.valueOf(7), NOW.plusSeconds(1));
        assertThat(wallet.getAvailableBalance()).isEqualByComparingTo("3");
        assertThat(wallet.getReservedBalance()).isZero();

        wallet.reserve(BigDecimal.valueOf(3), NOW.plusSeconds(2));
        wallet.settle(BigDecimal.valueOf(3), BigDecimal.ONE, NOW.plusSeconds(3));
        assertThat(wallet.getAvailableBalance()).isEqualByComparingTo("2");
        assertThat(wallet.getReservedBalance()).isZero();
    }

    @Test
    void settleRejectsInvalidOrInconsistentAmounts() {
        assertThatThrownBy(() -> wallet.settle(null, BigDecimal.ZERO, NOW))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> wallet.settle(BigDecimal.ZERO, null, NOW))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> wallet.settle(BigDecimal.ONE.negate(), BigDecimal.ZERO, NOW))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> wallet.settle(BigDecimal.ZERO, BigDecimal.ONE.negate(), NOW))
                .isInstanceOf(IllegalArgumentException.class);
        assertStateConflict(() -> wallet.settle(BigDecimal.ONE, BigDecimal.ZERO, NOW));

        wallet.reserve(BigDecimal.TEN, NOW);
        assertInsufficient(() -> wallet.settle(BigDecimal.TEN, BigDecimal.valueOf(11), NOW));
    }

    @Test
    void releaseRejectsInvalidOrInconsistentAmounts() {
        assertThatThrownBy(() -> wallet.release(null, NOW))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> wallet.release(BigDecimal.ONE.negate(), NOW))
                .isInstanceOf(IllegalArgumentException.class);
        assertStateConflict(() -> wallet.release(BigDecimal.ONE, NOW));

        wallet.reserve(BigDecimal.valueOf(3), NOW);
        wallet.release(BigDecimal.valueOf(3), NOW.plusSeconds(1));
        assertThat(wallet.getAvailableBalance()).isEqualByComparingTo("10");
        assertThat(wallet.getReservedBalance()).isZero();
    }

    @Test
    void correctionMustBeNonZeroAndCannotMakeBalanceNegative() {
        assertThatThrownBy(() -> wallet.correct(null, NOW))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> wallet.correct(BigDecimal.ZERO, NOW))
                .isInstanceOf(IllegalArgumentException.class);
        assertInsufficient(() -> wallet.correct(BigDecimal.valueOf(-11), NOW));

        wallet.correct(BigDecimal.valueOf(-4), NOW);
        wallet.correct(BigDecimal.valueOf(2), NOW.plusSeconds(1));
        assertThat(wallet.getAvailableBalance()).isEqualByComparingTo("8");
    }

    private void assertInsufficient(Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOfSatisfying(
                        ApiException.class,
                        exception -> {
                            assertThat(exception.errorCode())
                                    .isEqualTo(ErrorCode.INSUFFICIENT_CREDITS);
                            assertThat(exception.status().value()).isEqualTo(402);
                        });
    }

    private void assertStateConflict(Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOfSatisfying(
                        ApiException.class,
                        exception -> {
                            assertThat(exception.errorCode())
                                    .isEqualTo(ErrorCode.INVALID_STATE_TRANSITION);
                            assertThat(exception.status().value()).isEqualTo(409);
                        });
    }
}
