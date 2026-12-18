package com.sideproject.stockledger.calculator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.sideproject.stockledger.calculator.CashFlowCalculator.Category;
import com.sideproject.stockledger.calculator.CashFlowCalculator.Line;
import com.sideproject.stockledger.calculator.CashFlowCalculator.Result;

class CashFlowCalculatorTest {

	private static BigDecimal bd(String v) {
		return new BigDecimal(v);
	}

	private static Line line(String date, Category c, String amount, String interest) {
		return new Line(LocalDate.parse(date), c, bd(amount), interest == null ? null : bd(interest), false, "x");
	}

	@Test
	void groupsByMonthAndTotals() {
		List<Line> lines = List.of(
				line("2027-01-20", Category.EXPENSE, "-390", null),
				line("2027-01-05", Category.DIVIDEND, "8100", null),
				line("2027-01-10", Category.LOAN, "-204262", "4262"),
				line("2027-02-01", Category.EXPENSE, "-390", null));
		Result r = CashFlowCalculator.summarize(lines, YearMonth.of(2027, 1), 12);
		assertEquals(12, r.months().size());
		assertEquals(0, bd("-196552").compareTo(r.months().get(0).balance()));
		assertEquals(0, bd("-390").compareTo(r.months().get(1).balance()));
		assertEquals(0, BigDecimal.ZERO.compareTo(r.months().get(5).balance()));
		assertEquals(0, bd("-204262").compareTo(r.total().loan()));
		assertEquals(LocalDate.parse("2027-01-05"), r.months().get(0).lines().get(0).date());
		assertEquals(0, bd("4262").compareTo(r.interestTotal()));
	}

	@Test
	void dropsLinesOutsideWindow() {
		List<Line> lines = List.of(
				line("2026-11-30", Category.INCOME, "100", null),
				line("2027-12-01", Category.INCOME, "200", null));
		Result r = CashFlowCalculator.summarize(lines, YearMonth.of(2026, 12), 12);
		assertEquals(0, BigDecimal.ZERO.compareTo(r.total().income()));
		assertEquals(0, BigDecimal.ZERO.compareTo(r.total().balance()));
	}

	@Test
	void coverageRoundsHalfUp() {
		List<Line> lines = List.of(
				line("2027-01-05", Category.DIVIDEND, "16200", null),
				line("2027-01-10", Category.LOAN, "-21226", "21226"));
		Result r = CashFlowCalculator.summarize(lines, YearMonth.of(2027, 1), 12);
		assertEquals(bd("76"), r.coveragePercent().orElseThrow());
		assertEquals(0, bd("16200").compareTo(r.dividendTotal()));
	}

	@Test
	void coverageEmptyWhenNoInterest() {
		List<Line> lines = List.of(line("2027-01-05", Category.DIVIDEND, "100", null));
		Result r = CashFlowCalculator.summarize(lines, YearMonth.of(2027, 1), 12);
		assertTrue(r.coveragePercent().isEmpty());
	}

	@Test
	void tightestPicksEarliestOnTie() {
		List<Line> lines = List.of(
				line("2027-03-01", Category.EXPENSE, "-500", null),
				line("2027-05-01", Category.EXPENSE, "-500", null));
		Result r = CashFlowCalculator.summarize(lines, YearMonth.of(2027, 1), 12);
		assertEquals(YearMonth.of(2027, 3), r.tightest().month());
	}

	/** 月份那一列的配息只要有一筆是預估，就整格用虛線框（使用者 2026-12-17）。 */
	@Test
	void monthFlagsEstimatedDividend() {
		YearMonth first = YearMonth.of(2026, 12);
		Result r = CashFlowCalculator.summarize(List.of(
				new Line(LocalDate.of(2027, 1, 10), Category.DIVIDEND, new BigDecimal("8100"), null, true, "0050 配息"),
				new Line(LocalDate.of(2027, 2, 10), Category.DIVIDEND, new BigDecimal("500"), null, false, "0056 配息"),
				new Line(LocalDate.of(2027, 2, 12), Category.EXPENSE, new BigDecimal("-390"), null, true, "Netflix")),
				first, 12);
		assertTrue(r.months().get(1).dividendEstimated());
		assertEquals(false, r.months().get(2).dividendEstimated());
		assertEquals(false, r.months().get(0).dividendEstimated());
	}
}
