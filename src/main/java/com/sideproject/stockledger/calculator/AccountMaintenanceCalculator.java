package com.sideproject.stockledger.calculator;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;

/**
 * 整戶維持率（DR-074）：券商看的是同一個帳戶所有質押合計，不是每筆各算。純 Java、不依賴 Spring。
 * <ul>
 * <li>整戶維持率 ＝ 擔保市值合計 ÷ 借款本金合計 × 100（到 0.01%、HALF_UP，同 spec 5.5）</li>
 * <li>全部一起跌 d ＝ 1 − 門檻 × 本金 ÷ 擔保市值（到 0.01%、無條件捨去：往保守方向估）</li>
 * <li>追繳估算：還款 ＝ P − V ÷ T、多押市值 ＝ T × P − V（無條件進位到元，DR-084）</li>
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
	/**
	 * 追繳估算（DR-084）：要還多少本金，整戶才會回到 targetPercent。還款 ＝ P − V ÷ T，無條件進位到元（寧可多補）；
	 * 已經高於目標回 0；本金 ≤ 0 時為空。
	 */
	public static Optional<BigDecimal> repayToReach(BigDecimal collateralValue, BigDecimal principal,
			BigDecimal targetPercent) {
		if (principal.signum() <= 0) {
			return Optional.empty();
		}
		BigDecimal allowed = collateralValue.multiply(HUNDRED).divide(targetPercent, SCALE, RoundingMode.HALF_UP);
		return Optional.of(atLeastZero(principal.subtract(allowed)));
	}

	/**
	 * 追繳估算（DR-084）：要多押多少市值的股票，整戶才會回到 targetPercent。多押 ＝ T × P − V，無條件進位到元；
	 * 已經高於目標回 0；本金 ≤ 0 時為空。
	 */
	public static Optional<BigDecimal> collateralToReach(BigDecimal collateralValue, BigDecimal principal,
			BigDecimal targetPercent) {
		if (principal.signum() <= 0) {
			return Optional.empty();
		}
		BigDecimal needed = targetPercent.multiply(principal).divide(HUNDRED, SCALE, RoundingMode.HALF_UP);
		return Optional.of(atLeastZero(needed.subtract(collateralValue)));
	}

	/**
	 * 只有這一檔跌（C3，DR-090）：跌多少 %，整戶會剛好到 thresholdPercent。dᵢ ＝ (V − T × B) ÷ Vᵢ，到 0.01%、無條件捨去
	 * （往保守方向）。結果 ≥ 100 表示這檔跌到 0 也不會到門檻。整戶已經低於門檻、或這檔沒有市值時為空。
	 */
	public static Optional<BigDecimal> singleStockDropPercent(BigDecimal collateralValue, BigDecimal principal,
			BigDecimal thresholdPercent, BigDecimal stockValue) {
		return singleStockDrop(collateralValue, principal, thresholdPercent, stockValue)
			.map(d -> d.multiply(HUNDRED).setScale(2, RoundingMode.DOWN));
	}

	/**
	 * 只有這一檔跌時的觸發價（C3，DR-090）：Pᵢ × (1 − dᵢ)，到 0.01 元、無條件進位（價格到這裡就該注意，往保守方向）。
	 * 跌到 0 也不會到門檻、整戶已經低於門檻、或沒有市值時為空。
	 */
	public static Optional<BigDecimal> singleStockTriggerPrice(BigDecimal collateralValue, BigDecimal principal,
			BigDecimal thresholdPercent, BigDecimal stockValue, BigDecimal price) {
		return singleStockDrop(collateralValue, principal, thresholdPercent, stockValue)
			.filter(d -> d.compareTo(BigDecimal.ONE) < 0)
			.map(d -> price.multiply(BigDecimal.ONE.subtract(d)).setScale(2, RoundingMode.UP));
	}

	/** dᵢ（比率，沒有捨入）。 */
	private static Optional<BigDecimal> singleStockDrop(BigDecimal collateralValue, BigDecimal principal,
			BigDecimal thresholdPercent, BigDecimal stockValue) {
		if (stockValue.signum() <= 0 || principal.signum() <= 0) {
			return Optional.empty();
		}
		BigDecimal needed = thresholdPercent.multiply(principal).divide(HUNDRED, SCALE, RoundingMode.HALF_UP);
		BigDecimal room = collateralValue.subtract(needed);
		if (room.signum() <= 0) {
			return Optional.empty();
		}
		return Optional.of(room.divide(stockValue, SCALE, RoundingMode.HALF_UP));
	}

	private static BigDecimal atLeastZero(BigDecimal amount) {
		return amount.signum() <= 0 ? BigDecimal.ZERO : amount.setScale(0, RoundingMode.UP);
	}

}
