package com.sideproject.stockledger.calculator;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;

/**
 * 分割比例（spec 4.2-9、7.1-7、DR-072）。純 Java，不依賴 Spring。
 * 比例＝分割後股數 ÷ 分割前股數；反分割小於 1。
 */
public final class SplitRatioCalculator {

	private static final int SCALE = 10;

	/** 用價格算出的比例，和最接近的整數差超過 1% 就不採用。 */
	private static final BigDecimal TOLERANCE = new BigDecimal("0.01");

	private static final BigDecimal MIN_AUTO = BigDecimal.valueOf(2);

	private static final BigDecimal MAX_AUTO = BigDecimal.valueOf(100);

	private SplitRatioCalculator() {
	}

	/**
	 * 只有「恢復買賣參考價」表、沒有預告表時，用「停止前收盤 ÷ 參考價」推算比例。
	 * 證交所公式：參考價＝停止前收盤 ÷ 比例，參考價四捨五入到檔位，所以算回來會有一點誤差，取最接近的整數；
	 * 反分割（比例小於 1）取 1 ÷ 比例的整數 m，回 1/m。
	 *
	 * @return 比例；參考價不是正數，或離整數超過 1% 時 empty（只提醒，不自動記）
	 */
	public static Optional<BigDecimal> fromPrices(BigDecimal closeBeforeHalt, BigDecimal referencePrice) {
		if (referencePrice.signum() <= 0 || closeBeforeHalt.signum() <= 0) {
			return Optional.empty();
		}
		BigDecimal ratio = closeBeforeHalt.divide(referencePrice, SCALE, RoundingMode.HALF_UP);
		if (ratio.compareTo(BigDecimal.ONE) >= 0) {
			return nearestWhole(ratio);
		}
		BigDecimal inverse = referencePrice.divide(closeBeforeHalt, SCALE, RoundingMode.HALF_UP);
		return nearestWhole(inverse).map(m -> BigDecimal.ONE.divide(m, SCALE, RoundingMode.HALF_UP));
	}

	/** 系統能自動記的比例：2～100 的整數（和手動記分割的限制一樣，DR-058）。 */
	public static boolean isAutoRecordable(BigDecimal ratio) {
		return ratio.stripTrailingZeros().scale() <= 0 && ratio.compareTo(MIN_AUTO) >= 0
				&& ratio.compareTo(MAX_AUTO) <= 0;
	}

	/** 反分割比例 1/N 的誤差容許（公告比例存小數 8 位，例如 1/7 ＝ 0.14285714）。 */
	private static final BigDecimal REVERSE_TOLERANCE = new BigDecimal("0.0001");

	/**
	 * 反分割公告的比例（分割後 ÷ 分割前，小於 1）轉回「N 股併一股」的 N（DR-105）。
	 *
	 * @return N 是 2～100 的整數時回 N；不是反分割、不是整數或超過 100 時 empty
	 */
	public static Optional<Integer> reverseWhole(BigDecimal ratio) {
		if (ratio.signum() <= 0 || ratio.compareTo(BigDecimal.ONE) >= 0) {
			return Optional.empty();
		}
		BigDecimal inverse = BigDecimal.ONE.divide(ratio, SCALE, RoundingMode.HALF_UP);
		BigDecimal whole = inverse.setScale(0, RoundingMode.HALF_UP);
		if (whole.compareTo(MIN_AUTO) < 0 || whole.compareTo(MAX_AUTO) > 0) {
			return Optional.empty();
		}
		BigDecimal gap = inverse.subtract(whole).abs().divide(whole, SCALE, RoundingMode.HALF_UP);
		return gap.compareTo(REVERSE_TOLERANCE) <= 0 ? Optional.of(whole.intValueExact()) : Optional.empty();
	}

	private static Optional<BigDecimal> nearestWhole(BigDecimal value) {
		BigDecimal whole = value.setScale(0, RoundingMode.HALF_UP);
		if (whole.signum() <= 0) {
			return Optional.empty();
		}
		BigDecimal gap = value.subtract(whole).abs().divide(whole, SCALE, RoundingMode.HALF_UP);
		return gap.compareTo(TOLERANCE) <= 0 ? Optional.of(whole) : Optional.empty();
	}

}
