package com.sideproject.stockledger.calculator;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;

/** 報酬計算機的公式（spec 5.7，DR-101、DR-102）。預期值都可以手算驗證。 */
class ReturnEstimateCalculatorTest {

	private static PriceAdjustment event(String date, String preClose, String refPrice) {
		return new PriceAdjustment(LocalDate.parse(date), new BigDecimal(preClose), new BigDecimal(refPrice));
	}

	/** 30 ÷ 100 × (50 ÷ 48) × (120 ÷ 30) ＝ 1.25；731 天，年化 1.25^(365/731) − 1 ＝ 11.79%。 */
	@Test
	void historical_splitAndDividend() {
		HistoricalReturn r = ReturnEstimateCalculator.historical(LocalDate.parse("2024-01-01"), new BigDecimal("100"),
				LocalDate.parse("2026-01-01"), new BigDecimal("30"),
				List.of(event("2024-06-01", "50", "48"), event("2025-06-18", "120", "30")));
		assertThat(r.days()).isEqualTo(731);
		assertThat(r.multiple()).isEqualByComparingTo("1.2500");
		assertThat(r.annualizedPercent()).isEqualByComparingTo("11.79");
		assertThat(r.periodPercent()).isEqualByComparingTo("25.00");
	}

	/** 起點當天的事件已經反映在起點收盤價裡，不能再乘。 */
	@Test
	void historical_ignoresEventOnStartDay() {
		HistoricalReturn r = ReturnEstimateCalculator.historical(LocalDate.parse("2024-01-01"), new BigDecimal("100"),
				LocalDate.parse("2026-01-01"), new BigDecimal("125"), List.of(event("2024-01-01", "10", "5")));
		assertThat(r.multiple()).isEqualByComparingTo("1.2500");
	}

	/** 同一天兩種事件（例如同日除息又恢復買賣）兩筆都要乘：2 × 2 ＝ 4 倍。 */
	@Test
	void sameDayTwoKinds_bothApplied() {
		HistoricalReturn r = ReturnEstimateCalculator.historical(LocalDate.parse("2024-01-01"), new BigDecimal("100"),
				LocalDate.parse("2026-01-01"), new BigDecimal("100"),
				List.of(event("2025-03-03", "10", "5"), event("2025-03-03", "10", "5")));
		assertThat(r.multiple()).isEqualByComparingTo("4.0000");
	}

	/** 不滿 365 天只給期間報酬，不年化。 */
	@Test
	void historical_underOneYear() {
		HistoricalReturn r = ReturnEstimateCalculator.historical(LocalDate.parse("2026-05-20"), new BigDecimal("10.00"),
				LocalDate.parse("2026-12-18"), new BigDecimal("10.52"), List.of());
		assertThat(r.days()).isEqualTo(212);
		assertThat(r.annualizedPercent()).isNull();
		assertThat(r.periodPercent()).isEqualByComparingTo("5.20");
	}

	/** 100,000 × 1.1^20 ＝ 672,749.99… → 672,750。 */
	@Test
	void project_lumpOnly() {
		Projection p = ReturnEstimateCalculator.project(new BigDecimal("10"), 20, new BigDecimal("100000"), BigDecimal.ZERO);
		assertThat(p.invested()).isEqualByComparingTo("100000");
		assertThat(p.value()).isEqualByComparingTo("672750");
		assertThat(p.gain()).isEqualByComparingTo("572750");
		assertThat(p.totalReturnPercent()).isEqualByComparingTo("572.75");
	}

	/** 年化 12.682503013197% 剛好是月 1%：1,000 × (1.01^12 − 1) ÷ 0.01 × 1.01 ＝ 12,809.33 → 12,809（月初投入）。 */
	@Test
	void project_monthlyOnePercent() {
		Projection p = ReturnEstimateCalculator.project(new BigDecimal("12.682503013197"), 1, BigDecimal.ZERO,
				new BigDecimal("1000"));
		assertThat(p.invested()).isEqualByComparingTo("12000");
		assertThat(p.value()).isEqualByComparingTo("12809");
	}

	/** 0% 時公式會除以 0，改用 C × 12n。 */
	@Test
	void project_zeroRate() {
		Projection p = ReturnEstimateCalculator.project(BigDecimal.ZERO, 2, BigDecimal.ZERO, new BigDecimal("1000"));
		assertThat(p.value()).isEqualByComparingTo("24000");
		assertThat(p.gain()).isEqualByComparingTo("0");
		assertThat(p.totalReturnPercent()).isEqualByComparingTo("0.00");
	}

	@Test
	void project_negativeRate() {
		Projection p = ReturnEstimateCalculator.project(new BigDecimal("-50"), 1, new BigDecimal("1000"), BigDecimal.ZERO);
		assertThat(p.value()).isEqualByComparingTo("500");
		assertThat(p.gain()).isEqualByComparingTo("-500");
	}

}
