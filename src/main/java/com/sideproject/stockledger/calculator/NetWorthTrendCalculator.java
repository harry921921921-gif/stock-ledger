package com.sideproject.stockledger.calculator;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BiFunction;

import com.sideproject.stockledger.calculator.ChartScaleCalculator.Point;

/**
 * 總資產走勢圖（DR-091）。純 Java、不依賴 Spring。
 * <ul>
 * <li>某一天的股票市值 ＝ Σ 那天的股數 × 那天以前最新的收盤價（四捨五入到元）；完全沒有收盤價的那檔用成本，不猜價格</li>
 * <li>取點：過去每個月的月底，加上今天；不早於第一筆資料的那個月</li>
 * <li>折線座標：viewBox 寬 600、高 200，最小值在底、最大值在頂</li>
 * </ul>
 */
public final class NetWorthTrendCalculator {

	public static final int WIDTH = 600;

	public static final int HEIGHT = 200;

	private static final int SCALE = 10;

	private NetWorthTrendCalculator() {
	}

	/**
	 * @param trades 沒作廢的交易
	 * @param price  某檔股票在某一天（含）以前最新的收盤價
	 */
	public static BigDecimal stockValueOn(List<TradeEvent> trades, LocalDate day,
			BiFunction<Long, LocalDate, Optional<BigDecimal>> price) {
		Portfolio portfolio = PortfolioCalculator.compute(trades.stream().filter(t -> !t.date().isAfter(day)).toList(),
				List.of(), List.of());
		BigDecimal total = BigDecimal.ZERO;
		for (Position pos : portfolio.positions().values()) {
			if (pos.shares() <= 0) {
				continue;
			}
			total = total.add(price.apply(pos.stockId(), day)
				.map(p -> p.multiply(BigDecimal.valueOf(pos.shares())))
				.orElse(pos.cost()));
		}
		return total.setScale(0, RoundingMode.HALF_UP);
	}

	/** 過去每個月的月底加上今天，最多 months 個點（舊的在前）；不早於 first 的那個月。 */
	public static List<LocalDate> days(LocalDate first, LocalDate today, int months) {
		// 今天這個點代表本月（今天就是月底也只算一次）；再往前取過去每個月的月底
		List<LocalDate> out = new ArrayList<>();
		out.add(today);
		YearMonth earliest = YearMonth.from(first);
		YearMonth m = YearMonth.from(today).minusMonths(1);
		while (out.size() < months && !m.isBefore(earliest)) {
			out.add(0, m.atEndOfMonth());
			m = m.minusMonths(1);
		}
		return out;
	}

	/** 折線座標：x 平均分在 0～600；y 依 min～max 對應到 200～0（到 0.01）。只有一點或 max ＝ min 時放中間。 */
	public static List<Point> line(List<BigDecimal> values, BigDecimal min, BigDecimal max) {
		int n = values.size();
		BigDecimal range = max.subtract(min);
		BigDecimal width = BigDecimal.valueOf(WIDTH);
		BigDecimal height = BigDecimal.valueOf(HEIGHT);
		List<Point> points = new ArrayList<>();
		for (int i = 0; i < n; i++) {
			BigDecimal x = n == 1 ? width.divide(BigDecimal.TWO, 2, RoundingMode.HALF_UP)
					: width.multiply(BigDecimal.valueOf(i)).divide(BigDecimal.valueOf(n - 1L), 2, RoundingMode.HALF_UP);
			BigDecimal y = range.signum() <= 0 ? height.divide(BigDecimal.TWO, 2, RoundingMode.HALF_UP)
					: height.subtract(values.get(i).subtract(min).divide(range, SCALE, RoundingMode.HALF_UP).multiply(height))
						.setScale(2, RoundingMode.HALF_UP);
			points.add(new Point(x, y));
		}
		return points;
	}

}
