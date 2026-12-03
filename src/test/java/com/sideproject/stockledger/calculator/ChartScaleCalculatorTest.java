package com.sideproject.stockledger.calculator;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.sideproject.stockledger.calculator.ChartScaleCalculator.Segment;

/** 圖表的長度與位置（設計文件 2026-11-26-terminal-style 第 5 節）：模板只把數字放進 style。 */
class ChartScaleCalculatorTest {

	private static BigDecimal bd(String s) {
		return new BigDecimal(s);
	}

	/** 維持率條刻度 100%～200%：153.75% 在 53.75%，130% 在 30%，150% 在 50%。 */
	@Test
	void trackPosition() {
		assertThat(ChartScaleCalculator.trackPercent(bd("153.75"))).isEqualByComparingTo("53.75");
		assertThat(ChartScaleCalculator.trackPercent(bd("130"))).isEqualByComparingTo("30");
		assertThat(ChartScaleCalculator.trackPercent(bd("150"))).isEqualByComparingTo("50");
	}

	/** 超出刻度時停在兩端，數字照實顯示由畫面處理。 */
	@Test
	void trackClampsToEnds() {
		assertThat(ChartScaleCalculator.trackPercent(bd("95"))).isEqualByComparingTo("0");
		assertThat(ChartScaleCalculator.trackPercent(bd("260"))).isEqualByComparingTo("100");
	}

	/** 圓環：每段占總和的 %（到 0.01、HALF_UP）、剩下的 %、從哪裡開始（前面各段加總）。 */
	@Test
	void ringSegments() {
		List<Segment> ring = ChartScaleCalculator.ring(List.of(bd("1758090"), bd("80000")));
		assertThat(ring).hasSize(2);
		assertThat(ring.get(0).percent()).isEqualByComparingTo("95.65");
		assertThat(ring.get(0).rest()).isEqualByComparingTo("4.35");
		assertThat(ring.get(0).offset()).isEqualByComparingTo("0");
		assertThat(ring.get(1).percent()).isEqualByComparingTo("4.35");
		assertThat(ring.get(1).offset()).isEqualByComparingTo("95.65");
	}

	/** 半圓儀表：0 在最左、50 在正上方、100 在最右（圓心 110,112、半徑 90）。 */
	@Test
	void gaugePoints() {
		ChartScaleCalculator.Point left = ChartScaleCalculator.gaugePoint(BigDecimal.ZERO);
		assertThat(left.x()).isEqualByComparingTo("20");
		assertThat(left.y()).isEqualByComparingTo("112");
		ChartScaleCalculator.Point top = ChartScaleCalculator.gaugePoint(bd("50"));
		assertThat(top.x()).isEqualByComparingTo("110");
		assertThat(top.y()).isEqualByComparingTo("22");
		ChartScaleCalculator.Point right = ChartScaleCalculator.gaugePoint(bd("100"));
		assertThat(right.x()).isEqualByComparingTo("200");
		assertThat(right.y()).isEqualByComparingTo("112");
		ChartScaleCalculator.Point now = ChartScaleCalculator.gaugePoint(bd("53.75"));
		assertThat(now.x()).isEqualByComparingTo("120.58");
		assertThat(now.y()).isEqualByComparingTo("22.62");
	}

	/** 漲跌條：|值| ÷ 最大那一項的 |值| × 100；全部是 0 時都是 0。 */
	@Test
	void barsRelativeToLargest() {
		List<BigDecimal> bars = ChartScaleCalculator.bars(List.of(bd("-181420"), bd("-2353"), BigDecimal.ZERO));
		assertThat(bars.get(0)).isEqualByComparingTo("100");
		assertThat(bars.get(1)).isEqualByComparingTo("1.30");
		assertThat(bars.get(2)).isEqualByComparingTo("0");
		assertThat(ChartScaleCalculator.bars(List.of(BigDecimal.ZERO))).containsExactly(BigDecimal.ZERO);
	}

	/** 負數（例如透支的帳戶）當成 0，不畫；全部是 0 時每段都是 0。 */
	@Test
	void ringIgnoresNegativeAndEmpty() {
		List<Segment> ring = ChartScaleCalculator.ring(List.of(bd("100"), bd("-50"), bd("300")));
		assertThat(ring.get(0).percent()).isEqualByComparingTo("25");
		assertThat(ring.get(1).percent()).isEqualByComparingTo("0");
		assertThat(ring.get(2).offset()).isEqualByComparingTo("25");
		assertThat(ChartScaleCalculator.ring(List.of(BigDecimal.ZERO, BigDecimal.ZERO)))
			.allSatisfy(s -> assertThat(s.percent()).isEqualByComparingTo("0"));
	}

}
