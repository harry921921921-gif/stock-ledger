package com.sideproject.stockledger.calculator;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.sideproject.stockledger.calculator.DividendScheduleCalculator.ExDividend;

/** 配息資料補齊（DR-093）：一年配幾次、下次配息、最近除息、用金額對發放日。 */
class DividendScheduleCalculatorTest {

	private static final LocalDate TODAY = LocalDate.of(2026, 12, 17);

	private static ExDividend ex(String exDate, String cash, String payDate) {
		return new ExDividend(LocalDate.parse(exDate), cash == null ? null : new BigDecimal(cash),
				payDate == null ? null : LocalDate.parse(payDate));
	}

	/** 0056 季配：過去 12 個月 4 次（一年前那天不算，今天算）。 */
	@Test
	void timesPerYearCountsLastTwelveMonths() {
		List<ExDividend> list = List.of(ex("2025-12-17", "1.07", null), ex("2026-01-22", "0.866", null),
				ex("2026-04-23", "1.0", null), ex("2026-07-21", "1.35", null), ex("2026-10-22", "1.72", null));
		assertThat(DividendScheduleCalculator.timesPerYear(list, TODAY)).isEqualTo(4);
	}

	/** 只有配股、沒有現金股利的不算；以後才除息的預告也不算。 */
	@Test
	void timesPerYearIgnoresStockOnlyAndFuture() {
		List<ExDividend> list = List.of(ex("2026-03-01", null, null), ex("2026-06-01", "0", null),
				ex("2026-09-01", "2.5", null), ex("2027-01-05", "2.5", null));
		assertThat(DividendScheduleCalculator.timesPerYear(list, TODAY)).isEqualTo(1);
	}

	@Test
	void timesPerYearIsNullWhenNone() {
		assertThat(DividendScheduleCalculator.timesPerYear(List.of(ex("2024-05-01", "1", null)), TODAY)).isNull();
	}

	/** 資料不滿一年：最早一筆除息在一年內（新上市、或系統剛開始抓）。 */
	@Test
	void shortHistory() {
		assertThat(DividendScheduleCalculator.shortHistory(List.of(ex("2026-03-01", "1", null)), TODAY)).isTrue();
		assertThat(DividendScheduleCalculator.shortHistory(
				List.of(ex("2025-11-01", "1", null), ex("2026-03-01", "1", null)), TODAY)).isFalse();
	}

	/** 下次配息：發放日在今天以後（含今天）最早的一筆；已發放的、沒有發放日的不算。 */
	@Test
	void nextPayment() {
		List<ExDividend> list = List.of(ex("2026-10-22", "1.72", "2026-11-11"), ex("2027-01-21", "1.5", "2027-02-11"),
				ex("2026-12-11", "5.0", "2026-12-17"), ex("2027-04-01", "1.5", null));
		assertThat(DividendScheduleCalculator.nextPayment(list, TODAY)).contains(list.get(2));
		assertThat(DividendScheduleCalculator.nextPayment(list, TODAY.plusDays(1))).contains(list.get(1));
		assertThat(DividendScheduleCalculator.nextPayment(List.of(list.get(0)), TODAY)).isEmpty();
	}

	/** 最近除息：今天以前（含）有現金股利的，新的在前，最多 n 筆。 */
	@Test
	void recent() {
		List<ExDividend> list = List.of(ex("2026-01-22", "0.866", null), ex("2026-04-23", "1.0", null),
				ex("2026-07-21", "1.35", null), ex("2026-10-22", "1.72", null), ex("2027-01-21", "1.5", null),
				ex("2025-10-23", "0.866", null), ex("2026-02-01", null, null));
		assertThat(DividendScheduleCalculator.recent(list, TODAY, 4)).extracting(ExDividend::exDate)
			.containsExactly(LocalDate.of(2026, 10, 22), LocalDate.of(2026, 7, 21), LocalDate.of(2026, 4, 23),
					LocalDate.of(2026, 1, 22));
	}

	/** 櫃買 ETF 只給發放日和金額：對到「金額相同、發放日之前 60 天內最近」的除息。 */
	@Test
	void matchByAmount() {
		List<ExDividend> list = List.of(ex("2026-06-16", "0.28", null), ex("2026-09-16", "0.28", null),
				ex("2026-11-17", "0.28", null), ex("2026-11-20", "0.30", null));
		assertThat(DividendScheduleCalculator.matchByAmount(list, LocalDate.of(2026, 12, 11), new BigDecimal("0.280")))
			.contains(LocalDate.of(2026, 11, 17));
		// 金額不同、或距離超過 60 天都不對
		assertThat(DividendScheduleCalculator.matchByAmount(list, LocalDate.of(2026, 12, 11), new BigDecimal("0.29")))
			.isEmpty();
		assertThat(DividendScheduleCalculator.matchByAmount(List.of(list.get(0)), LocalDate.of(2026, 12, 11),
				new BigDecimal("0.28"))).isEmpty();
	}

}
