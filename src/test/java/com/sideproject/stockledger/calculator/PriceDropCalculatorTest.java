package com.sideproject.stockledger.calculator;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

/** 一天跌幅（DR-072）：門檻 30%。 */
class PriceDropCalculatorTest {

	private static final BigDecimal THRESHOLD = new BigDecimal("0.30");

	private static BigDecimal d(String s) {
		return new BigDecimal(s);
	}

	@Test
	void splitDropIsOverThreshold() {
		// 00662 一股拆五股：117.80 → 23.56
		assertThat(PriceDropCalculator.droppedAtLeast(d("117.80"), d("23.56"), THRESHOLD)).isTrue();
		assertThat(PriceDropCalculator.dropPercent(d("117.80"), d("23.56"))).isEqualTo(80);
	}

	@Test
	void exactlyThresholdCounts() {
		assertThat(PriceDropCalculator.droppedAtLeast(d("100"), d("70"), THRESHOLD)).isTrue();
		assertThat(PriceDropCalculator.droppedAtLeast(d("100"), d("71"), THRESHOLD)).isFalse();
	}

	@Test
	void riseIsNotDrop() {
		assertThat(PriceDropCalculator.droppedAtLeast(d("100"), d("110"), THRESHOLD)).isFalse();
		assertThat(PriceDropCalculator.droppedAtLeast(d("0"), d("10"), THRESHOLD)).isFalse();
	}

}
