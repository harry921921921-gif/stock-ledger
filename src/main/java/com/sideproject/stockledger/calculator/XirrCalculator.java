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
 * 規定不用 double，所以小數次方用 (1 + r)^t ＝ exp(t × ln(1 + r))，ln 與 exp 用 BigDecimal 級數自己算；
 * 用二分法在 −99.99%～1000% 找根（每一步一定縮小一半，不會像牛頓法那樣發散）。
 */
public final class XirrCalculator {

	/** 中間值的精度：34 位有效數字（IEEE decimal128），HALF_UP。 */
	private static final MathContext MC = new MathContext(34, RoundingMode.HALF_UP);

	private static final BigDecimal YEAR_DAYS = BigDecimal.valueOf(365);

	private static final BigDecimal LOW = new BigDecimal("-0.9999");

	private static final BigDecimal HIGH = BigDecimal.TEN;

	/** 二分法停止的區間寬度；結果只取到小數 4 位（百分比 2 位），夠用。 */
	private static final BigDecimal TOLERANCE = new BigDecimal("1E-12");

	/** 級數加到某一項小於這個值就停。 */
	private static final BigDecimal EPSILON = new BigDecimal("1E-40");

	private static final BigDecimal TWO = BigDecimal.valueOf(2);

	private static final BigDecimal HALF = new BigDecimal("0.5");

	private static final BigDecimal LN2 = lnNear1(TWO);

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
				default -> {
					// 配股、分割不是錢的進出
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
		BigDecimal logGrowth = ln(BigDecimal.ONE.add(rate));
		BigDecimal sum = BigDecimal.ZERO;
		for (int i = 0; i < amounts.size(); i++) {
			sum = sum.add(amounts.get(i).multiply(exp(years.get(i).multiply(logGrowth, MC).negate()), MC), MC);
		}
		return sum;
	}

	/** 自然對數（x > 0）：先乘除 2 把 x 拉到 0.5～2 之間，再用 atanh 級數。 */
	static BigDecimal ln(BigDecimal x) {
		if (x.signum() <= 0) {
			throw new IllegalArgumentException("ln 只接受正數");
		}
		int k = 0;
		BigDecimal m = x;
		while (m.compareTo(TWO) > 0) {
			m = m.divide(TWO, MC);
			k++;
		}
		while (m.compareTo(HALF) < 0) {
			m = m.multiply(TWO, MC);
			k--;
		}
		return lnNear1(m).add(LN2.multiply(BigDecimal.valueOf(k), MC), MC);
	}

	/** ln(m) ＝ 2 × Σ z^(2n+1) ÷ (2n+1)，z ＝ (m − 1) ÷ (m + 1)；m 在 0.5～2 之間收斂很快。 */
	private static BigDecimal lnNear1(BigDecimal m) {
		BigDecimal z = m.subtract(BigDecimal.ONE).divide(m.add(BigDecimal.ONE), MC);
		BigDecimal z2 = z.multiply(z, MC);
		BigDecimal power = z;
		BigDecimal sum = BigDecimal.ZERO;
		for (int n = 1;; n += 2) {
			BigDecimal term = power.divide(BigDecimal.valueOf(n), MC);
			sum = sum.add(term, MC);
			if (term.abs().compareTo(EPSILON) < 0) {
				break;
			}
			power = power.multiply(z2, MC);
		}
		return sum.multiply(TWO, MC);
	}

	/** e^y：先把 y 折半到絕對值 ≤ 0.5，泰勒級數算完再平方回來。 */
	static BigDecimal exp(BigDecimal y) {
		int halvings = 0;
		BigDecimal v = y;
		while (v.abs().compareTo(HALF) > 0) {
			v = v.divide(TWO, MC);
			halvings++;
		}
		BigDecimal sum = BigDecimal.ONE;
		BigDecimal term = BigDecimal.ONE;
		for (int n = 1;; n++) {
			term = term.multiply(v, MC).divide(BigDecimal.valueOf(n), MC);
			sum = sum.add(term, MC);
			if (term.abs().compareTo(EPSILON) < 0) {
				break;
			}
		}
		for (int i = 0; i < halvings; i++) {
			sum = sum.multiply(sum, MC);
		}
		return sum;
	}

}
