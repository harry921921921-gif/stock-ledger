package com.sideproject.stockledger.calculator;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * 報酬計算機的公式（spec 5.7，DR-101、DR-102）。純 Java、不依賴 Spring。
 *
 * <p>含息總倍數 ＝ 終點收盤 ÷ 起點收盤 × Π(前收盤 ÷ 參考價)，只乘起點之後（不含起點當天）到終點（含）的事件；
 * 年數 ＝ 天數 ÷ 365，年化 ＝ 倍數^(1 ÷ 年數) − 1，不滿 365 天不年化。
 *
 * <p>推估：單筆 FV₁ ＝ P(1 + r)^n；定期定額每月月初投入，月報酬 m ＝ (1 + r)^(1/12) − 1，
 * FV₂ ＝ C × ((1 + m)^(12n) − 1) ÷ m × (1 + m)；r ＝ 0 時 FV₂ ＝ C × 12n。
 */
public final class ReturnEstimateCalculator {

	private static final MathContext MC = BigDecimalMath.MC;

	private static final BigDecimal YEAR_DAYS = BigDecimal.valueOf(365);

	private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

	private static final BigDecimal TWELVE = BigDecimal.valueOf(12);

	private ReturnEstimateCalculator() {
	}

	public static HistoricalReturn historical(LocalDate start, BigDecimal startClose, LocalDate end, BigDecimal endClose,
			List<PriceAdjustment> events) {
		if (!end.isAfter(start)) {
			throw new IllegalArgumentException("終點要晚於起點");
		}
		requirePositive(startClose);
		requirePositive(endClose);
		BigDecimal multiple = endClose.divide(startClose, MC);
		for (PriceAdjustment e : events) {
			if (e.date().isAfter(start) && !e.date().isAfter(end)) {
				requirePositive(e.preClose());
				requirePositive(e.refPrice());
				multiple = multiple.multiply(e.preClose(), MC).divide(e.refPrice(), MC);
			}
		}
		long days = ChronoUnit.DAYS.between(start, end);
		BigDecimal annualized = null;
		if (days >= 365) {
			BigDecimal years = BigDecimal.valueOf(days).divide(YEAR_DAYS, MC);
			BigDecimal growth = BigDecimalMath.pow(multiple, BigDecimal.ONE.divide(years, MC));
			annualized = percent(growth.subtract(BigDecimal.ONE));
		}
		return new HistoricalReturn(start, end, days, multiple.setScale(4, RoundingMode.HALF_UP), annualized,
				percent(multiple.subtract(BigDecimal.ONE)));
	}

	public static Projection project(BigDecimal annualPercent, int years, BigDecimal lump, BigDecimal monthly) {
		BigDecimal growth = BigDecimal.ONE.add(annualPercent.divide(HUNDRED, MC));
		BigDecimal n = BigDecimal.valueOf(years);
		BigDecimal months = TWELVE.multiply(n);
		BigDecimal lumpValue = lump.multiply(BigDecimalMath.pow(growth, n), MC);
		BigDecimal monthlyValue;
		if (annualPercent.signum() == 0) {
			monthlyValue = monthly.multiply(months);
		}
		else {
			BigDecimal monthGrowth = BigDecimalMath.pow(growth, BigDecimal.ONE.divide(TWELVE, MC));
			BigDecimal m = monthGrowth.subtract(BigDecimal.ONE);
			BigDecimal accumulated = BigDecimalMath.pow(monthGrowth, months).subtract(BigDecimal.ONE).divide(m, MC);
			monthlyValue = monthly.multiply(accumulated, MC).multiply(monthGrowth, MC);
		}
		BigDecimal invested = lump.add(monthly.multiply(months)).setScale(0, RoundingMode.HALF_UP);
		BigDecimal value = lumpValue.add(monthlyValue, MC).setScale(0, RoundingMode.HALF_UP);
		BigDecimal gain = value.subtract(invested);
		return new Projection(invested, value, gain, percent(gain.divide(invested, MC)));
	}

	/** 比率 ×100 後 HALF_UP 到小數 2 位。 */
	private static BigDecimal percent(BigDecimal ratio) {
		return ratio.multiply(HUNDRED).setScale(2, RoundingMode.HALF_UP);
	}

	private static void requirePositive(BigDecimal price) {
		if (price.signum() <= 0) {
			throw new IllegalArgumentException("價格要是正數");
		}
	}

}
