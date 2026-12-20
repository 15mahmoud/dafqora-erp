package com.businessos.purchasing;

import com.businessos.common.BusinessException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PurchaseMathTest {
    @Test
    void usesExactDecimalAndRoundsTaxes() {
        var amount = PurchaseService.amounts(new BigDecimal("0.3333"), new BigDecimal("2.9969"),
                new BigDecimal("14.25"));
        assertThat(amount.subtotal()).isEqualByComparingTo("0.9989");
        assertThat(amount.tax()).isEqualByComparingTo("0.1423");
        assertThat(amount.total()).isEqualByComparingTo("1.1412");
    }

    @Test
    void rejectsTotalsOutsideDatabasePrecision() {
        assertThatThrownBy(() -> PurchaseService.amounts(new BigDecimal("999999999999999.9999"),
                new BigDecimal("2"), BigDecimal.ZERO))
                .isInstanceOf(BusinessException.class);
    }
}
