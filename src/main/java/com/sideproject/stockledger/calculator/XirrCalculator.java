package com.sideproject.stockledger.calculator;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 年化報酬率 XIRR（DR-100，設計文件 2026-12-18-xirr-design）。純 Java、不依賴 Spring。
 *
 * <p>找 r 使 Σ aᵢ ÷ (1 + r)^(dᵢ ÷ 365) ＝ 0，dᵢ 是第 i 筆距第一筆的天數（和 Excel XIRR 一樣用 365）。
 * 規定不用 double，所以小數次方用 (1 + r)^t ＝ exp(t × ln(1 + r))，ln 與 exp 用 BigDecimalMath（DR-101 搬出來共用）；
 * 用二分法在 −99.99%～1000% 找根（每一步一定縮小一半，不會像牛頓法那樣發散）。
 */
public final class XirrCalculator {

	/** 中間值的精度：34 位有效數字（IEEE decimal128），HALF_UP。 */
	private static final MathContext MC = BigDecimalMath.MC;

	private static final BigDecimal YEAR_DAYS = BigDecimal.valueOf(365);

	private static final BigDecimal LOW = new BigDecimal("-0.9999");

	private static final BigDecimal HIGH = BigDecimal.TEN;

	/** 二分法停止的區間寬度；結果只取到小數 4 位（百分比 2 位），夠用。 */
	private static final BigDecimal TOLERANCE = new BigDecimal("1E-12");

	private static final BigDecimal TWO = BigDecimal.valueOf(2);

	private XirrCalculator() {
	}

	public enum Status {
		/** 算得出來。 */
		OK,
		/** 第一筆到今天不滿 365 天，不年化（和利差「滿一年才用年化」同一個規則）。 */
		UNDER_ONE_YEAR,
		/** 只有付出或只有收回、沒有資料、找不到根。 */
		UNAVAILABLE
	}

	/** 一筆現金流：付出是負、收回是正。 */
	public record Flow(LocalDate date, BigDecimal amount) {
	}

	/** @param percent 年化報酬率（%），HALF_UP 到小數 2 位；狀態不是 OK 時為 null */
	public record Result(Status status, BigDecimal percent) {

		public static Result of(Status status) {
			return new Result(status, null);
		}

	}

	/**
	 * 股票的交易與配息轉成現金流（依日期排序）。
	 *
	 * @param marketValue 今天的市值；0 或 null（已賣光、沒有股價）不加最後一筆
	 */
	public static List<Flow> investmentFlows(List<TradeEvent> trades, List<DividendIncome> dividends,
			BigDecimal marketValue, LocalDate today) {
		List<Flow> flows = new ArrayList<>();
		for (TradeEvent t : trades) {
			switch (t.type()) {
				case OPENING, BUY -> flows.add(new Flow(t.date(), t.amount().negate()));
				case SELL -> flows.add(new Flow(t.date(), t.amount()));
				case CAPITAL_REDUCTION -> {
					// 減資退款是拿回來的錢（DR-105）
					if (t.amount().signum() > 0) {
						flows.add(new Flow(t.date(), t.amount()));
					}
				}
				default -> {
					// 配股、分割、反分割不是錢的進出
				}
			}
		}
		for (DividendIncome d : dividends) {
			flows.add(new Flow(d.date(), d.amount()));
		}
		if (marketValue != null && marketValue.signum() > 0) {
			flows.add(new Flow(today, marketValue));
		}
		flows.sort(Comparator.comparing(Flow::date));
		return flows;
	}

	/** 算年化報酬率；today 用來判斷滿不滿一年。 */
	public static Result compute(List<Flow> flows, LocalDate today) {
		List<Flow> nonZero = flows.stream().filter(f -> f.amount().signum() != 0).sorted(Comparator.comparing(Flow::date)).toList();
		boolean anyIn = nonZero.stream().anyMatch(f -> f.amount().signum() > 0);
		boolean anyOut = nonZero.stream().anyMatch(f -> f.amount().signum() < 0);
		if (!anyIn || !anyOut) {
			return Result.of(Status.UNAVAILABLE);
		}
		LocalDate first = nonZero.get(0).date();
		if (ChronoUnit.DAYS.between(first, today) < 365) {
			return Result.of(Status.UNDER_ONE_YEAR);
		}
		List<BigDecimal> years = nonZero.stream()
			.map(f -> BigDecimal.valueOf(ChronoUnit.DAYS.between(first, f.date())).divide(YEAR_DAYS, MC))
			.toList();
		List<BigDecimal> amounts = nonZero.stream().map(Flow::amount).toList();

		BigDecimal lo = LOW;
		BigDecimal hi = HIGH;
		int signLo = npv(amounts, years, lo).signum();
		int signHi = npv(amounts, years, hi).signum();
		if (signLo == 0) {
			return ok(lo);
		}
		if (signHi == 0) {
			return ok(hi);
		}
		if (signLo == signHi) {
			return Result.of(Status.UNAVAILABLE);
		}
		while (hi.subtract(lo).compareTo(TOLERANCE) > 0) {
			BigDecimal mid = lo.add(hi).divide(TWO, MC);
			int signMid = npv(amounts, years, mid).signum();
			if (signMid == 0) {
				return ok(mid);
			}
			if (signMid == signLo) {
				lo = mid;
			}
			else {
				hi = mid;
			}
		}
		return ok(lo.add(hi).divide(TWO, MC));
	}

	private static Result ok(BigDecimal rate) {
		return new Result(Status.OK, rate.movePointRight(2).setScale(2, RoundingMode.HALF_UP));
	}

	/** Σ aᵢ × exp(−tᵢ × ln(1 + r))。 */
	private static BigDecimal npv(List<BigDecimal> amounts, List<BigDecimal> years, BigDecimal rate) {
		BigDecimal logGrowth = BigDecimalMath.ln(BigDecimal.ONE.add(rate));
		BigDecimal sum = BigDecimal.ZERO;
		for (int i = 0; i < amounts.size(); i++) {
			sum = sum.add(amounts.get(i).multiply(BigDecimalMath.exp(years.get(i).multiply(logGrowth, MC).negate()), MC), MC);
		}
		return sum;
	}

}
