package com.sideproject.stockledger.calculator;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 反分割、減資後的股數與減資退款（spec 4.2-10、4.2-11、DR-105）。純 Java，不依賴 Spring。
 * 股數一律無條件捨去：不足一股的零頭由發行機構或公司折成現金發放，系統不算（已知限制）。擔保股數用同樣的算法。
 */
public final class CapitalReductionCalculator {

	private static final long PER_THOUSAND = 1000;

	private CapitalReductionCalculator() {
	}

	/** n 股併成一股後的股數：⌊held ÷ n⌋。 */
	public static long afterReverseSplit(long held, int n) {
		return held / n;
	}

	/** 每 1,000 股換發 perThousand 股後的股數：⌊held × perThousand ÷ 1000⌋。 */
	public static long afterReduction(long held, int perThousand) {
		return Math.multiplyExact(held, (long) perThousand) / PER_THOUSAND;
	}

	/** 減資退款 ＝ 持股 × 每股退還現金，元以下 DOWN（股款以元發放）。 */
	public static BigDecimal refund(long held, BigDecimal perShare) {
		return perShare.multiply(BigDecimal.valueOf(held)).setScale(0, RoundingMode.DOWN);
	}

}
