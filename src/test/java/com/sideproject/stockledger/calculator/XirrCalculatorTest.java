package com.sideproject.stockledger.calculator;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.sideproject.stockledger.calculator.XirrCalculator.Flow;
import com.sideproject.stockledger.calculator.XirrCalculator.Result;
import com.sideproject.stockledger.calculator.XirrCalculator.Status;
import com.sideproject.stockledger.entity.TradeType;

/** 年化報酬率 XIRR（DR-100）。預期值和 Excel XIRR 一樣用 365 天。 */
class XirrCalculatorTest {

	private static Flow flow(String date, long amount) {
		return new Flow(LocalDate.parse(date), BigDecimal.valueOf(amount));
	}

	/** Excel XIRR 說明文件的範例：37.34%。 */
	@Test
	void excelExample() {
		Result r = XirrCalculator.compute(List.of(flow("2008-01-01", -10000), flow("2008-03-01", 2750),
				flow("2008-10-30", 4250), flow("2009-02-15", 3250), flow("2009-04-01", 2750)), LocalDate.parse("2009-04-01"));
		assertThat(r.status()).isEqualTo(Status.OK);
		assertThat(r.percent()).isEqualByComparingTo("37.34");
	}

	/** 跨閏年 366 天賺 10%：1.1 ^ (365 ÷ 366) − 1 ＝ 9.97%。 */
	@Test
	void leapYearUses365Days() {
		Result r = XirrCalculator.compute(List.of(flow("2024-01-01", -1000), flow("2025-01-01", 1100)),
				LocalDate.parse("2025-01-01"));
		assertThat(r.percent()).isEqualByComparingTo("9.97");
	}

	/** 兩年賠一半：0.5 ^ 0.5 − 1 ＝ −29.26%（負的也算得出來）。 */
	@Test
	void loss() {
		Result r = XirrCalculator.compute(List.of(flow("2023-01-01", -1000), flow("2025-01-01", 500)),
				LocalDate.parse("2025-01-01"));
		assertThat(r.percent()).isEqualByComparingTo("-29.26");
	}

	/** 剛好 365 天算滿一年。 */
	@Test
	void exactlyOneYear() {
		Result r = XirrCalculator.compute(List.of(flow("2025-01-01", -1000), flow("2026-01-01", 1100)),
				LocalDate.parse("2026-01-01"));
		assertThat(r.status()).isEqualTo(Status.OK);
		assertThat(r.percent()).isEqualByComparingTo("10.00");
	}

	/** 第一筆到今天不滿 365 天：不年化。 */
	@Test
	void underOneYear() {
		Result r = XirrCalculator.compute(List.of(flow("2025-06-01", -1000), flow("2025-12-01", 1100)),
				LocalDate.parse("2025-12-01"));
		assertThat(r.status()).isEqualTo(Status.UNDER_ONE_YEAR);
		assertThat(r.percent()).isNull();
	}

	/** 只有付出、沒有收回，或什麼都沒有：算不出來。 */
	@Test
	void unavailable() {
		assertThat(XirrCalculator.compute(List.of(flow("2020-01-01", -1000)), LocalDate.parse("2025-01-01")).status())
			.isEqualTo(Status.UNAVAILABLE);
		assertThat(XirrCalculator.compute(List.of(), LocalDate.parse("2025-01-01")).status())
			.isEqualTo(Status.UNAVAILABLE);
	}

	/** 交易與配息轉成現金流：買進、期初是付出，賣出、配息、今天市值是收回；配股、分割不算。 */
	@Test
	void investmentFlowsFromEvents() {
		LocalDate today = LocalDate.parse("2025-12-01");
		List<TradeEvent> trades = List.of(
				trade(TradeType.OPENING, "2024-03-01", 100000),
				trade(TradeType.BUY, "2024-09-01", 50000),
				trade(TradeType.STOCK_DIVIDEND, "2024-10-01", 0),
				trade(TradeType.SPLIT, "2025-01-10", 0),
				trade(TradeType.SELL, "2025-06-01", 60000));
		List<DividendIncome> dividends = List.of(new DividendIncome(LocalDate.parse("2024-11-15"), 1L, new BigDecimal("3000")));

		List<Flow> flows = XirrCalculator.investmentFlows(trades, dividends, new BigDecimal("120000"), today);

		assertThat(flows).containsExactly(flow("2024-03-01", -100000), flow("2024-09-01", -50000),
				flow("2024-11-15", 3000), flow("2025-06-01", 60000), flow("2025-12-01", 120000));
		assertThat(XirrCalculator.compute(flows, today).percent()).isEqualByComparingTo("15.23");
	}

	/** 已經賣光（今天市值 0）：不加最後一筆。 */
	@Test
	void soldOutHasNoFinalValue() {
		List<Flow> flows = XirrCalculator.investmentFlows(
				List.of(trade(TradeType.BUY, "2023-01-01", 1000), trade(TradeType.SELL, "2024-01-01", 1200)), List.of(),
				BigDecimal.ZERO, LocalDate.parse("2025-01-01"));
		assertThat(flows).containsExactly(flow("2023-01-01", -1000), flow("2024-01-01", 1200));
	}

	/** 減資退款是收回的錢；反分割不是錢的進出（DR-105）。 */
	@Test
	void investmentFlows_capitalReductionRefundIsInflow() {
		List<Flow> flows = XirrCalculator.investmentFlows(List.of(trade(TradeType.BUY, "2023-01-01", 50000),
				trade(TradeType.REVERSE_SPLIT, "2023-06-01", 0), trade(TradeType.CAPITAL_REDUCTION, "2024-01-01", 3000)),
				List.of(), BigDecimal.ZERO, LocalDate.parse("2025-01-01"));
		assertThat(flows).containsExactly(flow("2023-01-01", -50000), flow("2024-01-01", 3000));
	}

	private static TradeEvent trade(TradeType type, String date, long amount) {
		return new TradeEvent(null, type, LocalDate.parse(date), 1L, 1000, BigDecimal.valueOf(amount), Map.of());
	}

}
