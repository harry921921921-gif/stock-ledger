package com.sideproject.stockledger.calculator;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;

/** 分割比例（DR-072）：用證交所「ETF 分割恢復買賣參考價」2026 年的實際資料。 */
class SplitRatioCalculatorTest {

	private static BigDecimal d(String s) {
		return new BigDecimal(s);
	}

	@Test
	void fromPricesExactSplit() {
		// 00662 富邦NASDAQ 2026-11-17：停止前收盤 117.80、參考價 23.56
		assertThat(SplitRatioCalculator.fromPrices(d("117.80"), d("23.56"))).get()
			.satisfies(r -> assertThat(r).isEqualByComparingTo("5"));
	}

	@Test
	void fromPricesRoundedReferencePrice() {
		// 00631L：443.15 ÷ 20.14 = 22.0035（參考價四捨五入到 0.01）
		assertThat(SplitRatioCalculator.fromPrices(d("443.15"), d("20.14"))).get()
			.satisfies(r -> assertThat(r).isEqualByComparingTo("22"));
		// 00685L：306.00 ÷ 12.75 = 24
		assertThat(SplitRatioCalculator.fromPrices(d("306.00"), d("12.75"))).get()
			.satisfies(r -> assertThat(r).isEqualByComparingTo("24"));
	}

	/** 反分割的公告比例 1/N 轉回「N 股併一股」（DR-105）。 */
	@Test
	void reverseWhole() {
		assertThat(SplitRatioCalculator.reverseWhole(d("0.14285714"))).contains(7);
		assertThat(SplitRatioCalculator.reverseWhole(d("0.5"))).contains(2);
		assertThat(SplitRatioCalculator.reverseWhole(d("0.2000000000"))).contains(5);
		assertThat(SplitRatioCalculator.reverseWhole(d("0.4"))).isEmpty();
		assertThat(SplitRatioCalculator.reverseWhole(d("2"))).isEmpty();
		assertThat(SplitRatioCalculator.reverseWhole(d("0.005"))).isEmpty();
	}

	@Test
	void fromPricesReverseSplit() {
		// 00674R 反分割：5.18 → 25.90，五個單位併成一個
		assertThat(SplitRatioCalculator.fromPrices(d("5.18"), d("25.90"))).get()
			.satisfies(r -> assertThat(r).isEqualByComparingTo("0.2"));
	}

	@Test
	void fromPricesNotCloseToWholeNumber() {
		// 100 ÷ 37 = 2.70，離 3 超過 1%
		assertThat(SplitRatioCalculator.fromPrices(d("100"), d("37"))).isEmpty();
	}

	@Test
	void fromPricesBadReference() {
		assertThat(SplitRatioCalculator.fromPrices(d("100"), d("0"))).isEmpty();
		assertThat(SplitRatioCalculator.fromPrices(d("100"), d("-1"))).isEmpty();
	}

	@Test
	void autoRecordableOnlyWholeTwoToHundred() {
		assertThat(SplitRatioCalculator.isAutoRecordable(d("8.00000000"))).isTrue();
		assertThat(SplitRatioCalculator.isAutoRecordable(d("100"))).isTrue();
		assertThat(SplitRatioCalculator.isAutoRecordable(d("2.5"))).isFalse();
		assertThat(SplitRatioCalculator.isAutoRecordable(d("1"))).isFalse();
		assertThat(SplitRatioCalculator.isAutoRecordable(d("101"))).isFalse();
		assertThat(SplitRatioCalculator.isAutoRecordable(d("0.2"))).isFalse();
	}

}
