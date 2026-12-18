package com.sideproject.stockledger.calculator;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 未來現金流依月份分組與加總（現金流設計文件）。純 Java、不依賴 Spring。
 * 收入為正、支出為負；範圍外的項目丟掉。
 */
public final class CashFlowCalculator {

	/** 中間值保留 10 位（CLAUDE.md 計算規則）。 */
	private static final int SCALE = 10;

	private CashFlowCalculator() {
	}

	public enum Category { DIVIDEND, INCOME, LOAN, EXPENSE }

	/** interest 是這筆裡的利息（借款以外是 null）。 */
	public record Line(LocalDate date, Category category, BigDecimal amount, BigDecimal interest,
			boolean estimate, String label) {
	}

	public record Month(YearMonth month, BigDecimal dividend, BigDecimal income, BigDecimal loan,
			BigDecimal expense, BigDecimal balance, List<Line> lines) {

		/** 這個月結餘是負的（錢不夠）；頁面只用它決定要不要標「不夠」。 */
		public boolean shortfall() {
			return balance.signum() < 0;
		}

		/** 這個月的配息有預估的部分；頁面用它把配息那一格加虛線框。 */
		public boolean dividendEstimated() {
			return lines.stream().anyMatch(l -> l.category() == Category.DIVIDEND && l.estimate());
		}
	}

	public record Result(List<Month> months, Month total, BigDecimal dividendTotal, BigDecimal interestTotal,
			Optional<BigDecimal> coveragePercent, Month tightest) {
	}

	public static Result summarize(List<Line> lines, YearMonth first, int months) {
		Objects.requireNonNull(lines, "lines");
		Objects.requireNonNull(first, "first");
		YearMonth last = first.plusMonths(months - 1L);

		List<Line> inRange = new ArrayList<>();
		BigDecimal interestSum = BigDecimal.ZERO;
		for (Line l : lines) {
			YearMonth ym = YearMonth.from(l.date());
			if (ym.isBefore(first) || ym.isAfter(last)) {
				continue;
			}
			inRange.add(l);
			if (l.interest() != null) {
				interestSum = interestSum.add(l.interest());
			}
		}
		inRange.sort(Comparator.comparing(Line::date));

		List<Month> result = new ArrayList<>();
		for (int i = 0; i < months; i++) {
			YearMonth ym = first.plusMonths(i);
			List<Line> monthLines = inRange.stream().filter(l -> YearMonth.from(l.date()).equals(ym)).toList();
			result.add(build(ym, monthLines));
		}
		Month total = build(first, inRange);

		Month tightest = result.get(0);
		for (Month m : result) {
			if (m.balance().compareTo(tightest.balance()) < 0) {
				tightest = m;
			}
		}

		BigDecimal dividendTotal = total.dividend();
		BigDecimal interestTotal = interestSum.abs();
		Optional<BigDecimal> coverage = interestTotal.signum() == 0 ? Optional.empty()
				: Optional.of(dividendTotal.divide(interestTotal, SCALE, RoundingMode.HALF_UP)
						.multiply(BigDecimal.valueOf(100)).setScale(0, RoundingMode.HALF_UP));
		return new Result(List.copyOf(result), total, dividendTotal, interestTotal, coverage, tightest);
	}

	private static Month build(YearMonth ym, List<Line> lines) {
		BigDecimal dividend = sum(lines, Category.DIVIDEND);
		BigDecimal income = sum(lines, Category.INCOME);
		BigDecimal loan = sum(lines, Category.LOAN);
		BigDecimal expense = sum(lines, Category.EXPENSE);
		BigDecimal balance = dividend.add(income).add(loan).add(expense);
		return new Month(ym, dividend, income, loan, expense, balance, List.copyOf(lines));
	}

	private static BigDecimal sum(List<Line> lines, Category c) {
		return lines.stream().filter(l -> l.category() == c).map(Line::amount)
				.reduce(BigDecimal.ZERO, BigDecimal::add);
	}
}
