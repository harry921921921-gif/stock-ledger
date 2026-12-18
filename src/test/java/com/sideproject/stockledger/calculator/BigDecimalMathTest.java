package com.sideproject.stockledger.calculator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.math.RoundingMode;

import org.junit.jupiter.api.Test;

/** 共用的 ln、exp、小數次方（DR-101；從 XirrCalculator 搬出來）。 */
class BigDecimalMathTest {

	private static final BigDecimal TOLERANCE = new BigDecimal("1E-25");

	@Test
	void lnOfEIsOne() {
		BigDecimal e = BigDecimalMath.exp(BigDecimal.ONE);
		assertThat(BigDecimalMath.ln(e).subtract(BigDecimal.ONE).abs()).isLessThan(TOLERANCE);
	}

	@Test
	void expUndoesLn() {
		BigDecimal x = new BigDecimal("6.798");
		assertThat(BigDecimalMath.exp(BigDecimalMath.ln(x)).subtract(x).abs()).isLessThan(TOLERANCE);
	}

	/** 1.1 的 20 次方 ＝ 6.727499949325611…（推估：10% 放 20 年）。 */
	@Test
	void powInteger() {
		assertThat(BigDecimalMath.pow(new BigDecimal("1.1"), BigDecimal.valueOf(20)).setScale(10, RoundingMode.HALF_UP))
			.isEqualByComparingTo("6.7274999493");
	}

	/** 開根號：1.25 的 0.5 次方 ＝ 1.1180339887…（兩年 1.25 倍換算年化）。 */
	@Test
	void powFraction() {
		assertThat(BigDecimalMath.pow(new BigDecimal("1.25"), new BigDecimal("0.5")).setScale(6, RoundingMode.HALF_UP))
			.isEqualByComparingTo("1.118034");
	}

	@Test
	void lnOfZeroThrows() {
		assertThatThrownBy(() -> BigDecimalMath.ln(BigDecimal.ZERO)).isInstanceOf(IllegalArgumentException.class);
	}

}
