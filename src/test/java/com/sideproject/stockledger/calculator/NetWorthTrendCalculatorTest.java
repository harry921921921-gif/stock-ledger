package com.sideproject.stockledger.calculator;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;

import com.sideproject.stockledger.calculator.ChartScaleCalculator.Point;
import com.sideproject.stockledger.entity.TradeType;

/** 總資產走勢圖（DR-091）：某一天的股票市值、取哪些日子、折線座標。 */
class NetWorthTrendCalculatorTest {

	private static final LocalDate BUY_DAY = LocalDate.of(2026, 1, 10);

	private static final List<TradeEvent> TRADES = List.of(
			new TradeEvent(1L, TradeType.BUY, BUY_DAY, 7L, 1000, bd("50000"), Map.of()));

	/** 買進 1,000 股、成本 50,000；1 月底收盤 60.25 → 市值 60,250。 */
	@Test
	void stockValueUsesCloseOnThatDay() {
		assertThat(NetWorthTrendCalculator.stockValueOn(TRADES, LocalDate.of(2026, 1, 31),
				(id, day) -> Optional.of(bd("60.25"))))
			.isEqualByComparingTo("60250");
	}

	/** 買進以前那一天還沒有持股。 */
	@Test
	void nothingBeforeFirstTrade() {
		assertThat(NetWorthTrendCalculator.stockValueOn(TRADES, BUY_DAY.minusDays(1), (id, day) -> Optional.of(bd("60"))))
			.isEqualByComparingTo("0");
	}

	/** 那一天以前完全沒有收盤價：用成本，不猜價格。 */
	@Test
	void missingPriceFallsBackToCost() {
		assertThat(NetWorthTrendCalculator.stockValueOn(TRADES, LocalDate.of(2026, 1, 31), (id, day) -> Optional.empty()))
			.isEqualByComparingTo("50000");
	}

	/** 過去每個月的月底加上今天，最多 months 個點；不早於第一筆資料的那個月。 */
	@Test
	void monthEndsUpToToday() {
		LocalDate today = LocalDate.of(2026, 6, 10);
		assertThat(NetWorthTrendCalculator.days(LocalDate.of(2026, 3, 15), today, 12)).containsExactly(
				LocalDate.of(2026, 3, 31), LocalDate.of(2026, 4, 30), LocalDate.of(2026, 5, 31), today);
		assertThat(NetWorthTrendCalculator.days(LocalDate.of(2020, 1, 1), today, 3)).containsExactly(
				LocalDate.of(2026, 4, 30), LocalDate.of(2026, 5, 31), today);
	}

	/** 今天剛好是月底：不重複。 */
	@Test
	void todayAtMonthEndCountedOnce() {
		LocalDate today = LocalDate.of(2026, 5, 31);
		assertThat(NetWorthTrendCalculator.days(LocalDate.of(2026, 4, 2), today, 12))
			.containsExactly(LocalDate.of(2026, 4, 30), today);
	}

	/** 折線（viewBox 寬 600、高 200）：最小值在底、最大值在頂，x 平均分。 */
	@Test
	void linePointsScaledToBox() {
		List<Point> points = NetWorthTrendCalculator.line(List.of(bd("100"), bd("200"), bd("150")), bd("100"), bd("200"));
		assertThat(points).extracting(Point::x).usingComparatorForType(BigDecimal::compareTo, BigDecimal.class)
			.containsExactly(bd("0"), bd("300"), bd("600"));
		assertThat(points).extracting(Point::y).usingComparatorForType(BigDecimal::compareTo, BigDecimal.class)
			.containsExactly(bd("200"), bd("0"), bd("100"));
	}

	/** 只有一個點、或最高等於最低：放在正中間。 */
	@Test
	void flatOrSinglePointCentered() {
		assertThat(NetWorthTrendCalculator.line(List.of(bd("5")), bd("5"), bd("5")))
			.singleElement()
			.satisfies(p -> {
				assertThat(p.x()).isEqualByComparingTo("300");
				assertThat(p.y()).isEqualByComparingTo("100");
			});
	}

	private static BigDecimal bd(String s) {
		return new BigDecimal(s);
	}

}
