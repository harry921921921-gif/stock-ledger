package com.sideproject.stockledger.calculator;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

/** 反分割、減資後的股數與退款（spec 4.2-10、4.2-11、DR-105）。 */
class CapitalReductionCalculatorTest {

	/** 00632R 七股併一股：零頭捨去。 */
	@Test
	void afterReverseSplit_floors() {
		assertThat(CapitalReductionCalculator.afterReverseSplit(7000, 7)).isEqualTo(1000);
		assertThat(CapitalReductionCalculator.afterReverseSplit(7006, 7)).isEqualTo(1000);
	}

	/** 每 1,000 股換發 700 股：不足一股捨去。 */
	@Test
	void afterReduction_floors() {
		assertThat(CapitalReductionCalculator.afterReduction(1000, 700)).isEqualTo(700);
		assertThat(CapitalReductionCalculator.afterReduction(1234, 700)).isEqualTo(863);
	}

	/** 退款 ＝ 持股 × 每股退還現金，元以下捨去。 */
	@Test
	void refund_roundsDownToYuan() {
		assertThat(CapitalReductionCalculator.refund(1000, new BigDecimal("3"))).isEqualByComparingTo("3000");
		assertThat(CapitalReductionCalculator.refund(1234, new BigDecimal("0.4567"))).isEqualByComparingTo("563");
		assertThat(CapitalReductionCalculator.refund(1000, BigDecimal.ZERO)).isEqualByComparingTo("0");
	}

}
