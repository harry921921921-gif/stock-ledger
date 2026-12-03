package com.sideproject.stockledger.calculator;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;

/**
 * 整戶維持率（DR-074）：券商看的是同一個帳戶所有質押合計，不是每筆各算。純 Java、不依賴 Spring。
 * <ul>
 * <li>整戶維持率 ＝ 擔保市值合計 ÷ 借款本金合計 × 100（到 0.01%、HALF_UP，同 spec 5.5）</li>
 * <li>全部一起跌 d ＝ 1 − 門檻 × 本金 ÷ 擔保市值（到 0.01%、無條件捨去：往保守方向估）</li>
 * </ul>
 */
public final class AccountMaintenanceCalculator {

	private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

	private static final int SCALE = 10;

	private AccountMaintenanceCalculator() {
	}

	/** 整戶維持率（%）；本金合計 ≤ 0 時沒有維持率。 */
	public static Optional<BigDecimal> percent(BigDecimal collateralValue, BigDecimal principal) {
		return StockMetricsCalculator.maintenancePercent(collateralValue, principal);
	}

	/**
	 * 全部股票一起跌多少（%）整戶會剛好到 thresholdPercent。已經低於門檻、或沒有擔保市值時為空。
	 */
	public static Optional<BigDecimal> uniformDropPercent(BigDecimal collateralValue, BigDecimal principal,
			BigDecimal thresholdPercent) {
		if (collateralValue.signum() <= 0 || principal.signum() <= 0) {
			return Optional.empty();
		}
		BigDecimal needed = thresholdPercent.multiply(principal).divide(HUNDRED, SCALE, RoundingMode.HALF_UP);
		BigDecimal drop = BigDecimal.ONE.subtract(needed.divide(collateralValue, SCALE, RoundingMode.HALF_UP))
			.multiply(HUNDRED)
			.setScale(2, RoundingMode.DOWN);
		return drop.signum() < 0 ? Optional.empty() : Optional.of(drop);
	}

}
