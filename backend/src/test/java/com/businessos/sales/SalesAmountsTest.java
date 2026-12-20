package com.businessos.sales;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class SalesAmountsTest {
    @Test
    void respectsExclusiveAndInclusiveRates() {
        BigDecimal qty = new BigDecimal("3");
        BigDecimal price = new BigDecimal("100");
        BigDecimal rate = new BigDecimal("14");
        assertThat(SalesService.gross(qty,price,rate,false)).isEqualByComparingTo("342.0000");
        assertThat(SalesService.gross(qty,price,rate,true)).isEqualByComparingTo("300.0000");
    }

    @Test
    void roundingPartialReturnsNeverCreatesAnExtraCredit() {
        BigDecimal total = new BigDecimal("3.0001");
        BigDecimal qty = new BigDecimal("3");
        BigDecimal one = SalesService.prorate(total,BigDecimal.ONE,qty);
        BigDecimal two = SalesService.prorate(total,new BigDecimal("2"),qty);
        BigDecimal three = SalesService.prorate(total,qty,qty);
        assertThat(one).isEqualByComparingTo("1.0000");
        assertThat(two.subtract(one)).isEqualByComparingTo("1.0001");
        assertThat(three).isEqualByComparingTo(total);
    }
}
