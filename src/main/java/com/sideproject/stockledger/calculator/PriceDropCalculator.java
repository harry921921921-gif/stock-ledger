package com.sideproject.stockledger.calculator;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 一天的跌幅（spec 4.2-9 安全網、DR-072）：台股一天最多跌 10%，跌超過門檻（30%）一定是分割、除權息這類公司事件。
 * 純 Java，不依賴 Spring。
 */
public final class PriceDropCalculator {

	private static final int SCALE = 10;

	private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

	private PriceDropCalculator() {
	}

	/** (前一個交易日收盤 − 今天收盤) ÷ 前一個交易日收盤 ≥ 門檻。前一天收盤不是正數回 false。 */
	public static boolean droppedAtLeast(BigDecimal previousClose, BigDecimal close, BigDecimal threshold) {
		if (previousClose.signum() <= 0) {
			return false;
		}
		return drop(previousClose, close).compareTo(threshold) >= 0;
	}

	/** 跌幅百分比四捨五入成整數（提醒文字用），例如 117.80 → 23.56 是 80。 */
	public static int dropPercent(BigDecimal previousClose, BigDecimal close) {
		return drop(previousClose, close).multiply(HUNDRED).setScale(0, RoundingMode.HALF_UP).intValueExact();
	}

	private static BigDecimal drop(BigDecimal previousClose, BigDecimal close) {
		return previousClose.subtract(close).divide(previousClose, SCALE, RoundingMode.HALF_UP);
	}

}
